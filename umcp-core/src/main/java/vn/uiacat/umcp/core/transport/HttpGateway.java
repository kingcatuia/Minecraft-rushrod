package vn.uiacat.umcp.core.transport;

import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsParameters;
import com.sun.net.httpserver.HttpsServer;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.BindException;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Pattern;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLParameters;
import vn.uiacat.umcp.core.Metrics;
import vn.uiacat.umcp.core.Text;
import vn.uiacat.umcp.core.UmcpLogger;
import vn.uiacat.umcp.core.auth.AuthDecision;
import vn.uiacat.umcp.core.auth.CredentialService;
import vn.uiacat.umcp.core.auth.EndpointMode;
import vn.uiacat.umcp.core.config.UmcpSettings;
import vn.uiacat.umcp.core.json.Json;
import vn.uiacat.umcp.core.mcp.JsonRpc;
import vn.uiacat.umcp.core.mcp.McpEngine;
import vn.uiacat.umcp.core.mcp.McpReply;
import vn.uiacat.umcp.core.mcp.McpRequest;
import vn.uiacat.umcp.core.mcp.ProtocolVersions;
import vn.uiacat.umcp.core.mcp.SessionManager;
import vn.uiacat.umcp.core.mcp.SseSink;
import vn.uiacat.umcp.core.security.AuditLog;
import vn.uiacat.umcp.core.security.FailureTracker;
import vn.uiacat.umcp.core.security.TokenBucketLimiter;
import vn.uiacat.umcp.core.spi.AdminNotifier;

/**
 * The network face of the connector: an HTTP(S) listener on the JDK's built-in server that authenticates every
 * request, throttles abusive clients and hands MCP traffic to the {@link McpEngine}. Network I/O and tool
 * waiting happen on this gateway's own threads - never on the game's main thread.
 *
 * <p>Order of checks for every request: IP lockout, per-IP rate limit, route, {@code Origin}, authentication,
 * body size, engine. A response computed under credentials that were replaced while the request ran is
 * discarded (401).
 */
public final class HttpGateway {
    private static final int BACKLOG = 128;
    private static final int HTTP_QUEUE = 512;
    private static final long BODY_DEADLINE_SECONDS = 20;
    private static final int MAX_BEARER_CHARS = 512;
    private static final int MAX_STREAMS_PER_IP = 8;
    private static final long PING_SECONDS = 15;
    private static final String JSON_TYPE = "application/json; charset=utf-8";
    private static final String ALLOW_HEADERS = "Authorization, Content-Type, Accept, Mcp-Session-Id, "
            + "MCP-Protocol-Version, Mcp-Method, Mcp-Name, Last-Event-ID";
    private static final Pattern SESSION_ID = Pattern.compile("[A-Za-z0-9_-]{8,128}");

    /** A point-in-time view for {@code /umcp status}. */
    public record Status(boolean running, boolean tls, String host, int port, int sessions, int streams,
                         int lockedClients) {
    }

    private enum Kind { STREAM, SSE, MESSAGES }

    private static final class Route {
        final Kind kind;
        final String endpoint;

        Route(Kind kind, String endpoint) {
            this.kind = kind;
            this.endpoint = endpoint;
        }

        static Route parse(String raw, String base, boolean dynamic) {
            if (raw == null || raw.indexOf('%') >= 0 || raw.indexOf('\\') >= 0 || raw.indexOf(';') >= 0) {
                return null;
            }
            String p = raw.length() > 1 && raw.endsWith("/") ? raw.substring(0, raw.length() - 1) : raw;
            if (!p.equals(base) && !p.startsWith(base + "/")) {
                return null;
            }
            String rest = p.substring(base.length());
            List<String> segs = new ArrayList<>();
            if (!rest.isEmpty()) {
                for (String s : rest.substring(1).split("/", -1)) {
                    if (s.isEmpty() || s.equals(".") || s.equals("..") || s.length() > 128) {
                        return null;
                    }
                    segs.add(s);
                }
            }
            if (dynamic) {
                if (segs.isEmpty()) {
                    return new Route(Kind.STREAM, null);
                }
                if (segs.size() == 1) {
                    return new Route(Kind.STREAM, segs.get(0));
                }
                Kind sub = segs.size() == 2 ? sub(segs.get(1)) : null;
                return sub == null ? null : new Route(sub, segs.get(0));
            }
            if (segs.isEmpty()) {
                return new Route(Kind.STREAM, null);
            }
            if (segs.size() == 1) {
                Kind sub = sub(segs.get(0));
                return sub != null ? new Route(sub, null) : new Route(Kind.STREAM, segs.get(0));
            }
            return null;
        }

        private static Kind sub(String s) {
            if (s.equals("sse")) {
                return Kind.SSE;
            }
            return s.equals("messages") ? Kind.MESSAGES : null;
        }
    }

    /** Everything the per-route handlers need to know about one authenticated request. */
    private static final class Ctx {
        final HttpExchange ex;
        final Headers in;
        final String ip;
        final long generation;
        final Route route;

        Ctx(HttpExchange ex, String ip, long generation, Route route) {
            this.ex = ex;
            this.in = ex.getRequestHeaders();
            this.ip = ip;
            this.generation = generation;
            this.route = route;
        }
    }

    private final UmcpSettings settings;
    private final CredentialService credentials;
    private final McpEngine engine;
    private final SessionManager sessions;
    private final Metrics metrics;
    private final AuditLog audit;
    private final AdminNotifier notifier;
    private final UmcpLogger log;
    private final Path dataDir;
    private final ClientIp clientIp;
    private final FailureTracker failures;
    private final TokenBucketLimiter ipLimiter;
    private final Set<String> allowedOrigins = new HashSet<>();
    private final boolean anyOrigin;
    private final AtomicLong lastAuthAudit = new AtomicLong();
    private final AtomicLong lastOriginAudit = new AtomicLong();

    private HttpServer server;
    private ThreadPoolExecutor httpPool;
    private ThreadPoolExecutor asyncPool;
    private ScheduledExecutorService scheduler;
    private volatile boolean running;

    public HttpGateway(UmcpSettings settings, CredentialService credentials, McpEngine engine,
                       SessionManager sessions, Metrics metrics, AuditLog audit, AdminNotifier notifier,
                       UmcpLogger log, Path dataDir) {
        this.settings = settings;
        this.credentials = credentials;
        this.engine = engine;
        this.sessions = sessions;
        this.metrics = metrics;
        this.audit = audit;
        this.notifier = notifier;
        this.log = log;
        this.dataDir = dataDir;
        this.clientIp = new ClientIp(settings.trustedProxies);
        this.failures = new FailureTracker(settings.maxFailures, settings.failureWindowSeconds * 1000L,
                settings.lockoutSeconds * 1000L);
        this.ipLimiter = new TokenBucketLimiter(settings.perIpPerMinute, settings.perIpBurst);
        boolean any = false;
        for (String o : settings.allowedOrigins) {
            String t = o.trim();
            if (t.equals("*")) {
                any = true;
            } else if (!t.isEmpty()) {
                allowedOrigins.add(stripSlash(t).toLowerCase(Locale.ROOT));
            }
        }
        this.anyOrigin = any;
    }

    // ================================================================== lifecycle

    public synchronized void start() throws IOException {
        if (running) {
            return;
        }
        InetSocketAddress address = new InetSocketAddress(settings.host, settings.port);
        if (address.isUnresolved()) {
            throw new IOException("cannot resolve server.host '" + settings.host + "'");
        }
        HttpServer created;
        try {
            if (settings.tlsEnabled) {
                created = createHttps(address);
            } else {
                created = HttpServer.create(address, BACKLOG);
            }
        } catch (BindException e) {
            throw new IOException("cannot listen on " + settings.host + ":" + settings.port
                    + " (is the port already in use?): " + e.getMessage(), e);
        } catch (GeneralSecurityException e) {
            throw new IOException("cannot set up TLS from server.tls.keystore: " + e.getMessage(), e);
        }
        int httpThreads = Math.max(settings.httpThreads, settings.maxConcurrentTools + 2);
        httpPool = new ThreadPoolExecutor(httpThreads, httpThreads, 60, TimeUnit.SECONDS,
                new LinkedBlockingQueue<>(HTTP_QUEUE), threads("umcp-http"), (task, pool) -> {
            metrics.rateLimited.increment();
            throw new RejectedExecutionException("the HTTP queue is full");
        });
        httpPool.allowCoreThreadTimeOut(true);
        int asyncThreads = Math.max(2, settings.maxConcurrentTools + 2);
        asyncPool = new ThreadPoolExecutor(asyncThreads, asyncThreads, 60, TimeUnit.SECONDS,
                new LinkedBlockingQueue<>(128), threads("umcp-async"), new ThreadPoolExecutor.AbortPolicy());
        asyncPool.allowCoreThreadTimeOut(true);
        ScheduledThreadPoolExecutor sched = new ScheduledThreadPoolExecutor(1, threads("umcp-gateway"));
        sched.setRemoveOnCancelPolicy(true);
        scheduler = sched;
        created.createContext("/", this::handle);
        created.setExecutor(httpPool);
        created.start();
        server = created;
        running = true;
        scheduler.scheduleWithFixedDelay(this::keepAlive, PING_SECONDS, PING_SECONDS, TimeUnit.SECONDS);
        metrics.startedMillis.set(System.currentTimeMillis());
    }

    private HttpServer createHttps(InetSocketAddress address) throws IOException, GeneralSecurityException {
        Path keystore = dataDir.resolve(settings.tlsKeystore).normalize();
        if (settings.tlsKeystore.startsWith("/") || settings.tlsKeystore.matches("^[A-Za-z]:.*")) {
            keystore = Path.of(settings.tlsKeystore);
        }
        SSLContext context = TlsSupport.context(keystore, settings.tlsKeystorePassword().toCharArray());
        HttpsServer https = HttpsServer.create(address, BACKLOG);
        https.setHttpsConfigurator(new HttpsConfigurator(context) {
            @Override
            public void configure(HttpsParameters params) {
                SSLParameters p = context.getDefaultSSLParameters();
                p.setProtocols(new String[]{"TLSv1.3", "TLSv1.2"});
                params.setSSLParameters(p);
            }
        });
        return https;
    }

    public synchronized void stop() {
        if (!running) {
            return;
        }
        running = false;
        sessions.invalidateAll();
        try {
            server.stop(1);
        } catch (RuntimeException e) {
            log.warn("The HTTP listener did not stop cleanly: " + e.getMessage());
        }
        server = null;
        for (java.util.concurrent.ExecutorService pool : List.of(httpPool, asyncPool, scheduler)) {
            pool.shutdownNow();
        }
    }

    public boolean isRunning() {
        return running;
    }

    /** The port the listener is really bound to. */
    public synchronized int boundPort() {
        return server == null ? -1 : server.getAddress().getPort();
    }

    public Status status() {
        int streams = 0;
        for (SessionManager.Session s : sessions.snapshot()) {
            if (s.streaming()) {
                streams++;
            }
        }
        return new Status(running, settings.tlsEnabled, settings.host, boundPort(), sessions.count(), streams,
                failures.lockedCount());
    }

    /** Periodic housekeeping that belongs to the gateway (the core calls this with its other sweeps). */
    public void sweep() {
        failures.sweep();
        ipLimiter.sweep(TimeUnit.MINUTES.toNanos(5));
    }

    // ================================================================== request handling

    private void handle(HttpExchange ex) {
        try {
            metrics.requests.increment();
            metrics.lastRequestMillis.set(System.currentTimeMillis());
            dispatch(ex);
        } catch (Throwable t) {
            log.error("Unexpected error in the HTTP gateway", t);
            try {
                fail(ex, 500, "internal error");
            } catch (Throwable ignored) {
                ex.close();
            }
        }
    }

    private void dispatch(HttpExchange ex) throws IOException {
        Headers in = ex.getRequestHeaders();
        String ip = clientIp.resolve(ex.getRemoteAddress().getAddress(), in.get("X-Forwarded-For"));
        String key = ClientIp.bucketKey(ip);
        String method = ex.getRequestMethod();

        long locked = failures.lockedForSeconds(key);
        if (locked > 0) {
            metrics.rateLimited.increment();
            fail(ex, 429, "too many failed attempts", "Retry-After", String.valueOf(locked));
            return;
        }
        if (!ipLimiter.tryAcquire(key)) {
            metrics.rateLimited.increment();
            fail(ex, 429, "rate limit exceeded", "Retry-After", "1");
            return;
        }
        boolean dynamic = credentials.current().endpointMode() == EndpointMode.DYNAMIC;
        Route route = Route.parse(ex.getRequestURI().getRawPath(), settings.basePath, dynamic);
        if (route == null) {
            fail(ex, 404, "not found");
            return;
        }
        String origin = in.getFirst("Origin");
        if (origin != null && !originAllowed(origin)) {
            metrics.rejectedOrigins.increment();
            if (throttle(lastOriginAudit)) {
                audit.record("origin.rejected", Json.obj("ip", ip, "origin", Text.sanitize(origin, 80)));
            }
            fail(ex, 403, "origin not allowed");
            return;
        }
        if ("OPTIONS".equals(method)) {
            preflight(ex, origin);
            return;
        }

        AuthDecision decision = credentials.authenticate(settings.authMode, route.endpoint, bearerOf(in));
        if (!decision.ok()) {
            rejectAuth(ex, decision, ip, key);
            return;
        }
        failures.recordSuccess(key);
        Ctx c = new Ctx(ex, ip, decision.generation(), route);

        switch (route.kind) {
            case STREAM:
                if ("POST".equals(method)) {
                    streamPost(c);
                } else if ("DELETE".equals(method)) {
                    streamDelete(c);
                } else {
                    fail(ex, 405, "method not allowed", "Allow", "POST, DELETE, OPTIONS");
                }
                break;
            case SSE:
                if (!settings.legacySse) {
                    fail(ex, 404, "not found");
                } else if ("GET".equals(method)) {
                    sseOpen(c);
                } else {
                    fail(ex, 405, "method not allowed", "Allow", "GET, OPTIONS");
                }
                break;
            default:
                if (!settings.legacySse) {
                    fail(ex, 404, "not found");
                } else if ("POST".equals(method)) {
                    sseMessage(c);
                } else {
                    fail(ex, 405, "method not allowed", "Allow", "POST, OPTIONS");
                }
        }
    }

    // ------------------------------------------------------------------ Streamable HTTP

    private void streamPost(Ctx c) throws IOException {
        String body = readBody(c);
        if (body == null) {
            return;
        }
        McpReply reply = engine.handlePost(new McpRequest(body, header(c.in, "MCP-Protocol-Version"),
                duplicateRouting(c.in), header(c.in, "Mcp-Method"), header(c.in, "Mcp-Name"),
                header(c.in, "Mcp-Session-Id"), c.generation, c.ip));
        if (credentials.generation() != c.generation) {
            fail(c.ex, 401, "unauthorized", "WWW-Authenticate", "Bearer realm=\"umcp\"");
            return;
        }
        send(c.ex, reply);
    }

    private void streamDelete(Ctx c) throws IOException {
        String sid = header(c.in, "Mcp-Session-Id");
        if (sid == null) {
            fail(c.ex, 400, "Mcp-Session-Id header is required");
            return;
        }
        if (sessions.get(sid, c.generation) == null) {
            fail(c.ex, 404, "session not found");
            return;
        }
        sessions.terminate(sid);
        commonHeaders(c.ex, c.ex.getResponseHeaders());
        c.ex.sendResponseHeaders(204, -1);
        c.ex.close();
    }

    // ------------------------------------------------------------------ legacy HTTP+SSE

    private void sseOpen(Ctx c) throws IOException {
        int mine = 0;
        for (SessionManager.Session s : sessions.snapshot()) {
            if (s.streaming() && c.ip.equals(s.clientIp())) {
                mine++;
            }
        }
        if (mine >= MAX_STREAMS_PER_IP) {
            fail(c.ex, 429, "too many open event streams from this address", "Retry-After", "5");
            return;
        }
        SessionManager.Session session = sessions.create(c.generation, ProtocolVersions.LATEST_HANDSHAKE, "unknown",
                "", c.ip);
        commonHeaders(c.ex, c.ex.getResponseHeaders());
        SseStream stream;
        try {
            stream = SseStream.start(c.ex);
        } catch (IOException e) {
            sessions.terminate(session.id());
            throw e;
        }
        session.attach(stream);
        String path = settings.basePath + (c.route.endpoint != null ? "/" + c.route.endpoint : "")
                + "/messages?sessionId=" + session.id();
        stream.send("endpoint", settings.publicUrl.isEmpty() ? path : settings.publicUrl + path);
    }

    private void sseMessage(Ctx c) throws IOException {
        String sid = queryParam(c.ex.getRequestURI().getRawQuery(), "sessionId");
        SessionManager.Session session = sid == null || !SESSION_ID.matcher(sid).matches() ? null
                : sessions.get(sid, c.generation);
        if (session == null) {
            fail(c.ex, 404, "session not found");
            return;
        }
        String body = readBody(c);
        if (body == null) {
            return;
        }
        McpReply reply = engine.handleSseMessage(new McpRequest(body, header(c.in, "MCP-Protocol-Version"),
                duplicateRouting(c.in), header(c.in, "Mcp-Method"), header(c.in, "Mcp-Name"), sid, c.generation,
                c.ip), session, asyncPool);
        if (credentials.generation() != c.generation) {
            fail(c.ex, 401, "unauthorized", "WWW-Authenticate", "Bearer realm=\"umcp\"");
            return;
        }
        send(c.ex, reply);
    }

    private void keepAlive() {
        try {
            for (SessionManager.Session s : sessions.snapshot()) {
                SseSink sink = s.sink();
                if (sink instanceof SseStream) {
                    SseStream stream = (SseStream) sink;
                    if (stream.stuck() || !stream.ping()) {
                        sessions.terminate(s.id());
                    }
                }
            }
        } catch (RuntimeException e) {
            log.error("The event-stream keep-alive failed", e);
        }
    }

    // ------------------------------------------------------------------ authentication failures

    private void rejectAuth(HttpExchange ex, AuthDecision d, String ip, String key) throws IOException {
        if (d.invalidCredential()) {
            metrics.authFailures.increment();
            metrics.lastAuthFailureMillis.set(System.currentTimeMillis());
            if (failures.recordFailure(key)) {
                metrics.lockouts.increment();
                String message = "Client " + ip + " is locked out for " + settings.lockoutSeconds
                        + " s after repeated invalid credentials.";
                log.warn(message);
                audit.record("auth.lockout", Json.obj("ip", ip, "seconds", settings.lockoutSeconds));
                notifier.securityAlert(message);
            } else if (throttle(lastAuthAudit)) {
                audit.record("auth.failed", Json.obj("ip", ip, "result", d.result().name()));
            }
        }
        switch (d.result()) {
            case NOT_FOUND:
                fail(ex, 404, "not found");
                break;
            case UNAUTHORIZED:
                fail(ex, 401, "unauthorized", "WWW-Authenticate", "Bearer realm=\"umcp\"");
                break;
            default:
                fail(ex, 503, "authentication is not available on this server");
        }
    }

    /** Extracts the bearer token; an unusable header yields an empty string so that it counts as a wrong token. */
    private static String bearerOf(Headers in) {
        List<String> values = in.get("Authorization");
        if (values == null || values.isEmpty()) {
            return null;
        }
        if (values.size() > 1) {
            return "";
        }
        String v = values.get(0).trim();
        if (v.length() < 8 || !v.regionMatches(true, 0, "Bearer ", 0, 7)) {
            return "";
        }
        String token = v.substring(7).trim();
        return token.length() > MAX_BEARER_CHARS ? token.substring(0, MAX_BEARER_CHARS + 1) : token;
    }

    // ------------------------------------------------------------------ body

    /** Reads and decodes the request body, or answers the error itself and returns null. */
    private String readBody(Ctx c) throws IOException {
        HttpExchange ex = c.ex;
        String type = c.in.getFirst("Content-Type");
        if (type == null || !type.toLowerCase(Locale.ROOT).startsWith("application/json")) {
            fail(ex, 415, "Content-Type must be application/json");
            return null;
        }
        int max = settings.maxBodyBytes;
        String declared = c.in.getFirst("Content-Length");
        if (declared != null) {
            long n;
            try {
                n = Long.parseLong(declared.trim());
            } catch (NumberFormatException e) {
                fail(ex, 400, "invalid Content-Length");
                return null;
            }
            if (n > max) {
                fail(ex, 413, "request body too large");
                return null;
            }
        }
        ScheduledFuture<?> watchdog = scheduler.schedule(ex::close, BODY_DEADLINE_SECONDS, TimeUnit.SECONDS);
        byte[] data;
        try (InputStream body = ex.getRequestBody()) {
            data = body.readNBytes(max + 1);
        } catch (IOException e) {
            ex.close(); // the client went away or was too slow
            return null;
        } finally {
            watchdog.cancel(false);
        }
        if (data.length > max) {
            fail(ex, 413, "request body too large");
            return null;
        }
        CharsetDecoder decoder = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT);
        try {
            return decoder.decode(ByteBuffer.wrap(data)).toString();
        } catch (CharacterCodingException e) {
            send(ex, McpReply.json(400, JsonRpc.error(null, JsonRpc.PARSE_ERROR, "Parse error", null)));
            return null;
        }
    }

    // ------------------------------------------------------------------ responses

    private void send(HttpExchange ex, McpReply reply) throws IOException {
        Headers out = ex.getResponseHeaders();
        commonHeaders(ex, out);
        if (reply.sessionId() != null) {
            out.set("Mcp-Session-Id", reply.sessionId());
        }
        if (reply.body() == null) {
            ex.sendResponseHeaders(reply.status(), -1);
            ex.close();
            return;
        }
        byte[] bytes = reply.body().getBytes(StandardCharsets.UTF_8);
        out.set("Content-Type", JSON_TYPE);
        ex.sendResponseHeaders(reply.status(), bytes.length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(bytes);
        }
    }

    /** Answers with a small JSON error. {@code headerPairs} are name, value, name, value, ... */
    private void fail(HttpExchange ex, int status, String message, String... headerPairs) throws IOException {
        Headers out = ex.getResponseHeaders();
        commonHeaders(ex, out);
        for (int i = 0; i + 1 < headerPairs.length; i += 2) {
            out.set(headerPairs[i], headerPairs[i + 1]);
        }
        byte[] bytes = Json.write(Json.obj("error", message)).getBytes(StandardCharsets.UTF_8);
        out.set("Content-Type", JSON_TYPE);
        ex.sendResponseHeaders(status, bytes.length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(bytes);
        }
    }

    private void preflight(HttpExchange ex, String origin) throws IOException {
        Headers out = ex.getResponseHeaders();
        commonHeaders(ex, out);
        out.set("Allow", "POST, GET, DELETE, OPTIONS");
        if (origin != null) {
            out.set("Access-Control-Allow-Methods", "POST, GET, DELETE, OPTIONS");
            out.set("Access-Control-Allow-Headers", ALLOW_HEADERS);
            out.set("Access-Control-Max-Age", "600");
        }
        ex.sendResponseHeaders(204, -1);
        ex.close();
    }

    private void commonHeaders(HttpExchange ex, Headers out) {
        out.set("Cache-Control", "no-store");
        out.set("X-Content-Type-Options", "nosniff");
        String origin = ex.getRequestHeaders().getFirst("Origin");
        if (origin != null && originAllowed(origin)) {
            out.set("Access-Control-Allow-Origin", origin);
            out.set("Vary", "Origin");
            out.set("Access-Control-Expose-Headers", "Mcp-Session-Id, MCP-Protocol-Version");
        }
    }

    // ------------------------------------------------------------------ helpers

    private boolean originAllowed(String origin) {
        return anyOrigin || allowedOrigins.contains(stripSlash(origin.trim()).toLowerCase(Locale.ROOT));
    }

    private static String stripSlash(String s) {
        return s.endsWith("/") ? s.substring(0, s.length() - 1) : s;
    }

    private static String header(Headers in, String name) {
        String v = in.getFirst(name);
        return v == null || v.isBlank() ? null : v.trim();
    }

    private static boolean duplicateRouting(Headers in) {
        for (String name : new String[]{"MCP-Protocol-Version", "Mcp-Method", "Mcp-Name"}) {
            List<String> v = in.get(name);
            if (v != null && v.size() > 1) {
                return true;
            }
        }
        return false;
    }

    private static String queryParam(String rawQuery, String name) {
        if (rawQuery == null) {
            return null;
        }
        for (String pair : rawQuery.split("&")) {
            int eq = pair.indexOf('=');
            if (eq > 0 && pair.substring(0, eq).equals(name)) {
                return pair.substring(eq + 1);
            }
        }
        return null;
    }

    /** At most one audit record per second for noisy, attacker-driven events. */
    private static boolean throttle(AtomicLong last) {
        long now = System.currentTimeMillis();
        long prev = last.get();
        return now - prev >= 1000 && last.compareAndSet(prev, now);
    }

    private static ThreadFactory threads(String prefix) {
        AtomicInteger n = new AtomicInteger();
        return r -> {
            Thread t = new Thread(r, prefix + "-" + n.incrementAndGet());
            t.setDaemon(true);
            return t;
        };
    }
}
