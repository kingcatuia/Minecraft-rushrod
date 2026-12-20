package vn.uiacat.umcp.core;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ProxySelector;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import vn.uiacat.umcp.core.auth.AuthMode;
import vn.uiacat.umcp.core.auth.CredentialSet;
import vn.uiacat.umcp.core.auth.EndpointMode;
import vn.uiacat.umcp.core.config.UmcpSettings;
import vn.uiacat.umcp.core.json.Json;
import vn.uiacat.umcp.core.json.JsonException;
import vn.uiacat.umcp.core.mcp.McpReply;
import vn.uiacat.umcp.core.mcp.McpRequest;
import vn.uiacat.umcp.core.mcp.ProtocolVersions;
import vn.uiacat.umcp.core.transport.TlsSupport;

/**
 * The checks behind {@code /umcp test}. Every check really exercises the running system (a TCP connection, an HTTP
 * request to the listener, the MCP engine, a round trip to the game's main thread). It never sends wrong
 * credentials - that would count toward the IP lockout - and it never contacts a third party.
 */
public final class SelfTest {
    public enum Level { PASS, WARN, FAIL, INFO }

    public record Check(String id, Level level, String detail) {
    }

    private SelfTest() {
    }

    public static List<Check> run(UmcpCore core) {
        List<Check> out = new ArrayList<>();
        UmcpSettings s = core.settings();
        if (s == null) {
            out.add(new Check("service", Level.FAIL, "the connector has not been started"));
            return out;
        }
        config(out, s);
        credentials(out, core, s);
        boolean listening = listener(out, core, s);
        if (listening) {
            httpProbe(out, core, s);
        }
        engine(out, core);
        tools(out, core);
        mainThread(out, core);
        tls(out, core, s);
        clientAddress(out, s);
        chat(out, s);
        return out;
    }

    private static void config(List<Check> out, UmcpSettings s) {
        if (!s.fatalProblems().isEmpty()) {
            out.add(new Check("config", Level.FAIL, String.join("; ", s.fatalProblems())));
        } else if (!s.problems().isEmpty()) {
            out.add(new Check("config", Level.WARN, "values replaced by safe defaults: "
                    + String.join("; ", s.problems())));
        } else {
            out.add(new Check("config", Level.PASS, "configuration is valid"));
        }
        for (String w : s.warnings()) {
            out.add(new Check("config-warning", Level.WARN, w));
        }
    }

    private static void credentials(List<Check> out, UmcpCore core, UmcpSettings s) {
        CredentialSet c = core.credentials().current();
        Path file = core.dataDir().resolve("credentials.json");
        boolean needsToken = s.authMode.needsToken();
        if (needsToken && !c.hasToken()) {
            out.add(new Check("credentials", Level.FAIL, "no access token is active (revoked). "
                    + "Run /umcp regenerate to create one - until then every request is refused."));
        } else if (!c.hasEndpoint()) {
            out.add(new Check("credentials", Level.FAIL, "no endpoint is active (revoked). "
                    + "Run /umcp regenerate to create one - until then every request is refused."));
        } else {
            out.add(new Check("credentials", Level.PASS, "generation " + c.generation() + ", token "
                    + (c.hasToken() ? c.tokenHint() : "(not required by auth.mode)") + ", endpoint "
                    + c.endpointMode().id()));
        }
        if (Files.isRegularFile(file)) {
            String perms = "";
            try {
                perms = " (" + java.nio.file.attribute.PosixFilePermissions.toString(Files.getPosixFilePermissions(file))
                        + ")";
            } catch (UnsupportedOperationException | IOException ignored) {
                // not a POSIX file system
            }
            out.add(new Check("credentials-file", Level.PASS, "saved to disk" + perms
                    + "; only hashes are stored for the token"));
        } else {
            out.add(new Check("credentials-file", Level.FAIL, "credentials.json does not exist"));
        }
    }

    private static boolean listener(List<Check> out, UmcpCore core, UmcpSettings s) {
        if (core.state() != UmcpCore.State.RUNNING) {
            out.add(new Check("listener", Level.FAIL, "the MCP endpoint is not running (state "
                    + core.state() + "). Use /umcp restart."));
            return false;
        }
        int port = portOf(core);
        String host = probeHost(s.host);
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(host, port), 2000);
            out.add(new Check("listener", Level.PASS, "accepting TCP connections on " + host + ":" + port));
            return true;
        } catch (IOException e) {
            out.add(new Check("listener", Level.FAIL, "cannot connect to " + host + ":" + port + " - "
                    + e.getMessage()));
            return false;
        }
    }

    /**
     * Sends one request without credentials to the real endpoint. A correct server answers 401 (token modes) -
     * proving the endpoint is reachable and that authentication is really enforced.
     */
    private static void httpProbe(List<Check> out, UmcpCore core, UmcpSettings s) {
        if (s.tlsEnabled) {
            out.add(new Check("http-probe", Level.INFO, "skipped: the built-in HTTPS listener uses your own "
                    + "certificate, which a loopback probe cannot validate. Test from the AI client instead."));
            return;
        }
        CredentialSet c = core.credentials().current();
        boolean dynamic = c.endpointMode() == EndpointMode.DYNAMIC;
        String path = s.basePath;
        boolean tokenMode = s.authMode != AuthMode.ENDPOINT_SECRET;
        if (tokenMode && dynamic && c.endpointId() != null) {
            path = path + "/" + c.endpointId();
        }
        URI uri = URI.create("http://" + hostLiteral(probeHost(s.host)) + ":" + portOf(core) + path);
        HttpClient client = HttpClient.newBuilder().proxy(ProxySelector.of(null))
                .connectTimeout(Duration.ofSeconds(3)).build();
        HttpRequest.Builder req = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(5));
        if (tokenMode) {
            req.header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(
                    "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"ping\"}"));
        } else {
            req.GET(); // endpoint-secret: the bare base path has no endpoint id and must not resolve
        }
        try {
            HttpResponse<String> r = client.send(req.build(), HttpResponse.BodyHandlers.ofString());
            int expected = tokenMode ? 401 : 404;
            if (r.statusCode() == expected) {
                out.add(new Check("http-probe", Level.PASS, (tokenMode ? "a request without a token is refused (401)"
                        : "the bare endpoint path does not resolve (404)") + " - authentication is enforced"));
            } else if (r.statusCode() == 429) {
                out.add(new Check("http-probe", Level.WARN, "the probe was rate limited (429); try again shortly"));
            } else {
                out.add(new Check("http-probe", Level.FAIL, "expected HTTP " + expected + " but got "
                        + r.statusCode() + " - authentication may not be enforced"));
            }
        } catch (IOException e) {
            out.add(new Check("http-probe", Level.FAIL, "the probe request failed: " + e.getMessage()));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            out.add(new Check("http-probe", Level.WARN, "interrupted"));
        }
    }

    /** Drives the MCP engine in-process the way a client would: initialize, then tools/list. */
    private static void engine(List<Check> out, UmcpCore core) {
        long generation = core.credentials().generation();
        String initialize = Json.write(Json.obj("jsonrpc", "2.0", "id", 1L, "method", "initialize", "params",
                Json.obj("protocolVersion", ProtocolVersions.LATEST_HANDSHAKE, "capabilities", Json.obj(),
                        "clientInfo", Json.obj("name", "umcp-self-test", "version", "1"))));
        McpReply init = core.engine().handlePost(new McpRequest(initialize, null, false, null, null, null, generation,
                "self-test"));
        if (init.status() != 200 || init.sessionId() == null) {
            out.add(new Check("mcp-initialize", Level.FAIL, "initialize answered HTTP " + init.status()));
            return;
        }
        String sid = init.sessionId();
        try {
            Map<String, Object> result = Json.asObject(Json.asObject(Json.parse(init.body())).get("result"));
            Map<String, Object> info = Json.asObject(result.get("serverInfo"));
            out.add(new Check("mcp-initialize", Level.PASS, "initialize ok, protocol "
                    + result.get("protocolVersion") + ", server " + info.get("name")));
            String list = Json.write(Json.obj("jsonrpc", "2.0", "id", 2L, "method", "tools/list"));
            McpReply tl = core.engine().handlePost(new McpRequest(list, ProtocolVersions.LATEST_HANDSHAKE, false, null,
                    null, sid, generation, "self-test"));
            Map<String, Object> listed = Json.asObject(Json.asObject(Json.parse(tl.body())).get("result"));
            int n = Json.asArray(listed.get("tools")).size();
            int expected = core.tools().visible().size();
            out.add(new Check("mcp-tools-list", n == expected ? Level.PASS : Level.FAIL,
                    "tools/list returned " + n + " tool(s); the registry has " + expected + " enabled"));
        } catch (JsonException | RuntimeException e) {
            out.add(new Check("mcp-initialize", Level.FAIL, "unexpected reply: " + e.getMessage()));
        } finally {
            core.sessions().terminate(sid);
        }
    }

    private static void tools(List<Check> out, UmcpCore core) {
        int all = core.tools().all().size();
        int visible = core.tools().visible().size();
        if (all == 0) {
            out.add(new Check("tools", Level.WARN, "no tools are registered"));
        } else if (visible == 0) {
            out.add(new Check("tools", Level.WARN, all + " tool(s) registered but every group is disabled "
                    + "(tools.groups in config.yml)"));
        } else {
            out.add(new Check("tools", Level.PASS, visible + " of " + all + " tool(s) visible to AI clients"));
        }
    }

    private static void mainThread(List<Check> out, UmcpCore core) {
        long start = System.nanoTime();
        try {
            core.gameThread().submit(() -> Boolean.TRUE).get(5, TimeUnit.SECONDS);
            long ms = (System.nanoTime() - start) / 1_000_000L;
            Level level = ms < 250 ? Level.PASS : Level.WARN;
            out.add(new Check("main-thread", level, "a task ran on the game's main thread after " + ms + " ms"
                    + (level == Level.WARN ? " (the server may be lagging)" : "")));
        } catch (TimeoutException e) {
            out.add(new Check("main-thread", Level.FAIL, "the game's main thread did not run a task within 5 s "
                    + "(tools that read the world would time out)"));
        } catch (ExecutionException e) {
            out.add(new Check("main-thread", Level.FAIL, "the main-thread task failed: " + e.getCause()));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static void tls(List<Check> out, UmcpCore core, UmcpSettings s) {
        if (!s.tlsEnabled) {
            if (s.publicUrl.startsWith("https://")) {
                out.add(new Check("tls", Level.INFO, "HTTPS is provided by a reverse proxy or tunnel in front of "
                        + "this listener (server.public-url is https://)"));
            } else if (!UmcpSettings.isLoopback(s.host)) {
                out.add(new Check("tls", Level.WARN, "plain HTTP on a non-loopback address"));
            } else {
                out.add(new Check("tls", Level.INFO, "plain HTTP on loopback only; put an HTTPS reverse proxy or "
                        + "tunnel in front of it for ChatGPT, Claude or Gemini"));
            }
            return;
        }
        try {
            Path keystore = core.dataDir().resolve(s.tlsKeystore).normalize();
            out.add(new Check("tls", Level.PASS, TlsSupport.describe(keystore, s.tlsKeystorePassword().toCharArray())));
        } catch (IOException | java.security.GeneralSecurityException e) {
            out.add(new Check("tls", Level.FAIL, "cannot read the key store: " + e.getMessage()));
        }
    }

    private static void clientAddress(List<Check> out, UmcpSettings s) {
        boolean proxied = !s.publicUrl.isEmpty() && UmcpSettings.isLoopback(s.host);
        if (s.trustedProxies.isEmpty()) {
            if (proxied) {
                out.add(new Check("client-address", Level.WARN, "server.public-url suggests a reverse proxy or tunnel, "
                        + "but server.trusted-proxies is empty: every client looks like the proxy's address, so one "
                        + "abusive client could lock out or throttle all of them. Add the proxy's address."));
            } else {
                out.add(new Check("client-address", Level.INFO, "client addresses come from the TCP connection"));
            }
        } else {
            out.add(new Check("client-address", Level.INFO, "X-Forwarded-For is believed only from "
                    + s.trustedProxies + " - make sure only your own proxy can reach this port"));
        }
    }

    private static void chat(List<Check> out, UmcpSettings s) {
        if (!s.chat.enabled) {
            out.add(new Check("ai-chat", Level.INFO, "AI chat is off (chat.enabled: false)"));
            return;
        }
        var p = s.chat.activeProvider();
        if (p == null) {
            out.add(new Check("ai-chat", Level.FAIL, "chat.provider '" + s.chat.providerId
                    + "' is not defined under chat.providers"));
            return;
        }
        String problem = p.problem(true);
        out.add(new Check("ai-chat", problem == null ? Level.PASS : Level.FAIL, problem == null
                ? "provider '" + p.id() + "' (" + p.type() + ", model " + p.model() + ") is configured; use "
                + "/umcp chat status for a live connection check"
                : "provider '" + p.id() + "': " + problem));
    }

    // ------------------------------------------------------------------ helpers

    private static int portOf(UmcpCore core) {
        String listening = core.listening();
        int colon = listening.lastIndexOf(':');
        int slash = listening.indexOf('/', colon);
        try {
            return Integer.parseInt(listening.substring(colon + 1, slash < 0 ? listening.length() : slash));
        } catch (NumberFormatException e) {
            return core.settings().port;
        }
    }

    private static String probeHost(String bindHost) {
        if (bindHost.isEmpty() || bindHost.equals("0.0.0.0")) {
            return "127.0.0.1";
        }
        if (bindHost.equals("::") || bindHost.equals("[::]")) {
            return "::1";
        }
        return bindHost;
    }

    private static String hostLiteral(String host) {
        return host.indexOf(':') >= 0 && !host.startsWith("[") ? "[" + host + "]" : host;
    }
}
