package vn.uiacat.umcp.core;

import java.io.IOException;
import java.net.ProxySelector;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import vn.uiacat.umcp.core.auth.CredentialService;
import vn.uiacat.umcp.core.config.ConfigSource;
import vn.uiacat.umcp.core.config.UmcpSettings;
import vn.uiacat.umcp.core.json.Json;
import vn.uiacat.umcp.core.json.JsonException;
import vn.uiacat.umcp.core.mcp.Tool;
import vn.uiacat.umcp.core.mcp.ToolResult;
import vn.uiacat.umcp.core.mcp.Tools;
import vn.uiacat.umcp.core.spi.AdminNotifier;
import vn.uiacat.umcp.core.spi.GameThread;

/**
 * Helpers for the integration tests.
 *
 * <p><b>What these tests are, and are not.</b> They start the real gateway on a loopback port and talk to it with a
 * real HTTP client, so they exercise authentication, credential rotation, sessions, SSE, limits and the MCP
 * protocol for real. The Minecraft main thread is replaced by {@link FakeMainThread} and the tools are the
 * {@code test_*} tools below, so nothing here is Minecraft data and none of it replaces testing on a Paper server.
 */
final class TestSupport {
    static final String PROTOCOL = "2025-06-18";

    private TestSupport() {
    }

    /** A single thread that runs submitted tasks in order, standing in for the Minecraft main thread. */
    static final class FakeMainThread implements GameThread, AutoCloseable {
        static final String NAME = "fake-main-thread";
        private final ExecutorService exec = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, NAME);
            t.setDaemon(true);
            return t;
        });

        @Override
        public <T> CompletableFuture<T> submit(Callable<T> task) {
            CompletableFuture<T> future = new CompletableFuture<>();
            exec.execute(() -> {
                if (future.isCancelled()) {
                    return;
                }
                try {
                    future.complete(task.call());
                } catch (Throwable t) {
                    future.completeExceptionally(t);
                }
            });
            return future;
        }

        @Override
        public void close() {
            exec.shutdownNow();
        }
    }

    static int freePort() {
        try (ServerSocket s = new ServerSocket(0)) {
            return s.getLocalPort();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Builds a nested config map from dotted keys: {@code cfg("server.port", 1, "auth.mode", "bearer")}. */
    @SuppressWarnings("unchecked")
    static Map<String, Object> cfg(Object... keyValues) {
        Map<String, Object> root = new LinkedHashMap<>();
        for (int i = 0; i + 1 < keyValues.length; i += 2) {
            String[] parts = ((String) keyValues[i]).split("\\.");
            Map<String, Object> cur = root;
            for (int k = 0; k < parts.length - 1; k++) {
                cur = (Map<String, Object>) cur.computeIfAbsent(parts[k], x -> new LinkedHashMap<String, Object>());
            }
            cur.put(parts[parts.length - 1], keyValues[i + 1]);
        }
        return root;
    }

    static void deleteTree(Path dir) {
        try (Stream<Path> walk = Files.walk(dir)) {
            walk.sorted(Comparator.reverseOrder()).forEach(p -> p.toFile().delete());
        } catch (IOException ignored) {
            // best effort
        }
    }

    // ================================================================== test tools

    /** Protocol-test tools. {@code test_write} is in the confirmation-required {@code world} group. */
    static List<Tool> testTools() {
        List<Tool> tools = new ArrayList<>();
        tools.add(Tools.define("test_echo").description("Test tool: returns its text argument.").group("read")
                .schema(Tools.schema().string("text", "text to echo", true).build()).readOnly()
                .handler((ctx, args) -> {
                    String text = (String) args.get("text");
                    return ToolResult.data(Json.obj("echo", ctx.onGameThread(() -> text),
                            "session", ctx.sessionId() == null ? "none" : "yes"));
                }).build());
        tools.add(Tools.define("test_thread").description("Test tool: says which thread ran the game-side task.")
                .group("read").readOnly().handler((ctx, args) -> {
                    String name = ctx.onGameThread(() -> Thread.currentThread().getName());
                    String caller = Thread.currentThread().getName();
                    return ToolResult.data(Json.obj("gameSide", name, "callerIsGameThread",
                            caller.equals(FakeMainThread.NAME)));
                }).build());
        tools.add(Tools.define("test_slow").description("Test tool: waits on the calling thread, then echoes.")
                .group("read").schema(Tools.schema().integer("ms", "milliseconds to wait", true, 0L, 5000L)
                        .string("text", "text", true).build()).readOnly().handler((ctx, args) -> {
                            Thread.sleep(((Number) args.get("ms")).longValue());
                            return ToolResult.data(Json.obj("echo", ctx.onGameThread(() -> args.get("text"))));
                        }).build());
        tools.add(Tools.define("test_block_main").description("Test tool: occupies the main thread for a while.")
                .group("read").schema(Tools.schema().integer("ms", "milliseconds to block", true, 0L, 10000L).build())
                .readOnly().handler((ctx, args) -> {
                    long ms = ((Number) args.get("ms")).longValue();
                    ctx.onGameThread(() -> {
                        Thread.sleep(ms);
                        return 1;
                    });
                    return ToolResult.text("finished");
                }).build());
        tools.add(Tools.define("test_write").description("Test tool in a confirmation-required group.")
                .group("world").schema(Tools.schema().string("value", "value", true).build()).write(false, true)
                .handler((ctx, args) -> ToolResult.text("done:" + args.get("value"))).build());
        return tools;
    }

    // ================================================================== harness

    /** A running connector on a loopback port with a fake main thread and the test tools. */
    static final class Harness implements AutoCloseable {
        final Path dir;
        final FakeMainThread main = new FakeMainThread();
        final List<String> alerts = new CopyOnWriteArrayList<>();
        final List<String> approvals = new CopyOnWriteArrayList<>();
        final int port;
        UmcpCore core;
        UmcpSettings settings;
        UmcpCore.StartReport report;
        String token;
        String endpointId;
        private final Object[] overrides;

        private Harness(Path dir, int port, Object[] overrides) {
            this.dir = dir;
            this.port = port;
            this.overrides = overrides;
        }

        static Harness start(Object... overrides) {
            try {
                Path dir = Files.createTempDirectory("umcp-test-");
                Harness h = new Harness(dir, freePort(), overrides);
                h.boot(true);
                return h;
            } catch (IOException e) {
                throw new IllegalStateException(e);
            }
        }

        /** Starts a fresh core over the same data directory (a "server restart"). */
        void boot(boolean captureFirstRun) {
            Object[] base = {"server.host", "127.0.0.1", "server.port", port, "auth.mode", "bearer",
                    "auth.endpoint-mode", "dynamic", "tools.groups.world.enabled", true, "tools.timeout-ms", 1500,
                    "audit.enabled", true, "server.trusted-proxies", List.of()};
            List<Object> all = new ArrayList<>(List.of(base));
            all.addAll(List.of(overrides));
            Map<String, Object> map = cfg(all.toArray());
            settings = UmcpSettings.parse(ConfigSource.ofMap(map), name -> null);
            AdminNotifier notifier = new AdminNotifier() {
                @Override
                public void confirmationRequested(String id, String tool, String preview, String origin, long ttl) {
                    approvals.add(id + ":" + tool);
                }

                @Override
                public void securityAlert(String message) {
                    alerts.add(message);
                }
            };
            core = new UmcpCore(dir, UmcpLogger.silent(), main, notifier, "test", Clock.systemUTC());
            for (Tool t : testTools()) {
                core.tools().register(t);
            }
            report = core.start(settings);
            if (!report.ok()) {
                throw new IllegalStateException("start failed: " + report.errors());
            }
            if (captureFirstRun) {
                Optional<CredentialService.Reveal> reveal = core.takeReveal();
                token = reveal.map(CredentialService.Reveal::token).orElse(null);
                endpointId = reveal.map(CredentialService.Reveal::endpointId).orElse(null);
            } else {
                endpointId = core.credentials().current().endpointId();
            }
        }

        void restart() {
            core.stop();
            boot(false);
        }

        String base() {
            return "http://127.0.0.1:" + port;
        }

        /** The MCP URL for the current endpoint id. */
        String url() {
            return base() + "/mcp" + (endpointId != null ? "/" + endpointId : "");
        }

        String url(String endpoint, String suffix) {
            return base() + "/mcp" + (endpoint != null ? "/" + endpoint : "") + suffix;
        }

        @Override
        public void close() {
            core.stop();
            main.close();
            deleteTree(dir);
        }
    }

    // ================================================================== HTTP

    record Response(int status, String body, HttpHeaders headers) {
        String header(String name) {
            return headers.firstValue(name).orElse(null);
        }

        Map<String, Object> json() {
            try {
                return Json.asObject(Json.parse(body));
            } catch (JsonException e) {
                throw new IllegalStateException("not JSON: " + body, e);
            }
        }

        Map<String, Object> result() {
            return Json.asObject(json().get("result"));
        }

        Map<String, Object> error() {
            return Json.asObject(json().get("error"));
        }
    }

    private static final HttpClient CLIENT = HttpClient.newBuilder().proxy(ProxySelector.of(null))
            .connectTimeout(Duration.ofSeconds(5)).build();

    static HttpClient client() {
        return CLIENT;
    }

    /** POSTs JSON. {@code token} may be null. {@code headers} are name, value pairs. */
    static Response post(String url, String token, String body, String... headers) {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(15))
                .header("Content-Type", "application/json").header("Accept", "application/json, text/event-stream")
                .POST(HttpRequest.BodyPublishers.ofString(body));
        if (token != null) {
            b.header("Authorization", "Bearer " + token);
        }
        for (int i = 0; i + 1 < headers.length; i += 2) {
            b.setHeader(headers[i], headers[i + 1]); // replaces a default of the same name
        }
        return send(b.build());
    }

    static Response request(String method, String url, String token, String... headers) {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(15))
                .method(method, HttpRequest.BodyPublishers.noBody());
        if (token != null) {
            b.header("Authorization", "Bearer " + token);
        }
        for (int i = 0; i + 1 < headers.length; i += 2) {
            b.setHeader(headers[i], headers[i + 1]);
        }
        return send(b.build());
    }

    private static Response send(HttpRequest request) {
        try {
            HttpResponse<String> r = CLIENT.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            return new Response(r.statusCode(), r.body(), r.headers());
        } catch (IOException | InterruptedException e) {
            throw new IllegalStateException("request failed: " + e, e);
        }
    }

    // ================================================================== JSON-RPC bodies

    static String rpc(long id, String method, Object params) {
        Map<String, Object> m = Json.obj("jsonrpc", "2.0", "id", id, "method", method);
        if (params != null) {
            m.put("params", params);
        }
        return Json.write(m);
    }

    static String initializeBody() {
        return rpc(1, "initialize", Json.obj("protocolVersion", PROTOCOL, "capabilities", Json.obj(),
                "clientInfo", Json.obj("name", "umcp-test-client", "version", "1")));
    }

    /** Runs the handshake and returns the session id. */
    static String handshake(String url, String token) {
        Response init = post(url, token, initializeBody());
        if (init.status() != 200 || init.header("Mcp-Session-Id") == null) {
            throw new IllegalStateException("initialize failed: " + init.status() + " " + init.body());
        }
        String sid = init.header("Mcp-Session-Id");
        Response done = post(url, token, "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}",
                "Mcp-Session-Id", sid, "MCP-Protocol-Version", PROTOCOL);
        if (done.status() != 202) {
            throw new IllegalStateException("notifications/initialized answered " + done.status());
        }
        return sid;
    }

    static Response call(String url, String token, String sid, long id, String tool, Map<String, Object> args) {
        return post(url, token, rpc(id, "tools/call", Json.obj("name", tool, "arguments", args)),
                "Mcp-Session-Id", sid, "MCP-Protocol-Version", PROTOCOL);
    }

    static Response listTools(String url, String token, String sid) {
        return post(url, token, rpc(2, "tools/list", null), "Mcp-Session-Id", sid, "MCP-Protocol-Version", PROTOCOL);
    }

    static boolean toolIsError(Response r) {
        return Boolean.TRUE.equals(r.result().get("isError"));
    }

    static String toolText(Response r) {
        List<Object> content = Json.asArray(r.result().get("content"));
        return Json.asString(Json.asObject(content.get(0)).get("text"));
    }

    // ================================================================== SSE client

    record SseEvent(String name, String data) {
    }

    /** Reads a legacy SSE stream on a background thread. */
    static final class SseClient implements AutoCloseable {
        final BlockingQueue<SseEvent> events = new LinkedBlockingQueue<>();
        final CompletableFuture<Void> ended = new CompletableFuture<>();
        volatile int status;
        private final Thread reader;
        private volatile java.io.InputStream stream;

        SseClient(String url, String token) {
            HttpRequest req = HttpRequest.newBuilder(URI.create(url)).header("Authorization", "Bearer " + token)
                    .header("Accept", "text/event-stream").GET().build();
            CompletableFuture<HttpResponse<java.io.InputStream>> future = CLIENT.sendAsync(req,
                    HttpResponse.BodyHandlers.ofInputStream());
            reader = new Thread(() -> {
                try {
                    HttpResponse<java.io.InputStream> r = future.get(10, TimeUnit.SECONDS);
                    status = r.statusCode();
                    stream = r.body();
                    try (java.io.BufferedReader br = new java.io.BufferedReader(
                            new java.io.InputStreamReader(r.body(), StandardCharsets.UTF_8))) {
                        String name = null;
                        StringBuilder data = new StringBuilder();
                        String line;
                        while ((line = br.readLine()) != null) {
                            if (line.isEmpty()) {
                                if (name != null || data.length() > 0) {
                                    events.add(new SseEvent(name == null ? "message" : name, data.toString()));
                                }
                                name = null;
                                data.setLength(0);
                            } else if (line.startsWith("event:")) {
                                name = line.substring(6).trim();
                            } else if (line.startsWith("data:")) {
                                if (data.length() > 0) {
                                    data.append('\n');
                                }
                                data.append(line.substring(5).stripLeading());
                            }
                        }
                    }
                    ended.complete(null);
                } catch (Exception e) {
                    ended.complete(null);
                }
            }, "test-sse-reader");
            reader.setDaemon(true);
            reader.start();
        }

        SseEvent next(long seconds) throws InterruptedException {
            return events.poll(seconds, TimeUnit.SECONDS);
        }

        @Override
        public void close() {
            try {
                if (stream != null) {
                    stream.close();
                }
            } catch (IOException ignored) {
                // closing
            }
        }
    }
}
