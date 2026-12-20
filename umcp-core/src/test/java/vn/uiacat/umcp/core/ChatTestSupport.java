package vn.uiacat.umcp.core;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import vn.uiacat.umcp.core.chat.ChatFailure;
import vn.uiacat.umcp.core.chat.ChatFormatter;
import vn.uiacat.umcp.core.chat.ChatService;
import vn.uiacat.umcp.core.chat.ChatSettings;
import vn.uiacat.umcp.core.chat.ChatSink;
import vn.uiacat.umcp.core.chat.provider.AiProvider;
import vn.uiacat.umcp.core.chat.provider.AiProviderException;
import vn.uiacat.umcp.core.chat.provider.AiSession;
import vn.uiacat.umcp.core.chat.provider.AiStep;
import vn.uiacat.umcp.core.chat.provider.AiToolCall;
import vn.uiacat.umcp.core.chat.provider.AiToolOutput;
import vn.uiacat.umcp.core.config.ConfigSource;
import vn.uiacat.umcp.core.json.Json;
import vn.uiacat.umcp.core.json.JsonException;

/**
 * Helpers for the AI chat tests.
 *
 * <p><b>What these tests are, and are not.</b> {@link ScriptedProvider} stands in for an AI provider: the chat
 * service, the real MCP engine and the real tools run for real, but the "AI" says what the test script tells it to.
 * {@link MockApiServer} is a local HTTP server that replies in the wire format the providers' documentation
 * describes, so the adapters' request and response handling can be checked. Neither proves that a real provider
 * accepts these requests; only a call with a real API key can, and none was made.
 */
final class ChatTestSupport {
    private ChatTestSupport() {
    }

    // ================================================================== clock

    static final class TestClock extends Clock {
        private volatile long millis;

        TestClock(long start) {
            this.millis = start;
        }

        void advance(long ms) {
            millis += ms;
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return Instant.ofEpochMilli(millis);
        }

        @Override
        public long millis() {
            return millis;
        }
    }

    // ================================================================== scripted provider

    static AiStep text(String t) {
        return new AiStep(t, List.of(), AiStep.Finish.END);
    }

    static AiStep call(String id, String name, Object... argKeyValues) {
        return new AiStep("", List.of(new AiToolCall(id, name, Json.obj(argKeyValues))), AiStep.Finish.TOOL_CALLS);
    }

    static final class ScriptedProvider implements AiProvider {
        record Round(Context context, String userMessage, List<AiToolOutput> outputs, int index) {
        }

        interface Script {
            AiStep step(Round round) throws AiProviderException, InterruptedException;
        }

        final List<Context> contexts = new CopyOnWriteArrayList<>();
        final List<Round> rounds = new CopyOnWriteArrayList<>();
        volatile Script script = r -> text("ok");
        volatile ProbeResult probeResult = new ProbeResult(true, true, "scripted probe");

        @Override
        public String type() {
            return "scripted";
        }

        @Override
        public AiSession open(Context c) {
            contexts.add(c);
            return new AiSession() {
                private String user;
                private int index;

                @Override
                public AiStep start(String message) throws AiProviderException {
                    user = message;
                    return run(new Round(c, message, List.of(), index++));
                }

                @Override
                public AiStep submit(List<AiToolOutput> outputs) throws AiProviderException {
                    return run(new Round(c, user, outputs, index++));
                }

                private AiStep run(Round r) throws AiProviderException {
                    rounds.add(r);
                    try {
                        return script.step(r);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        throw new AiProviderException(AiProviderException.Kind.CANCELLED, "cancelled");
                    }
                }
            };
        }

        @Override
        public ProbeResult probe(Duration timeout) {
            return probeResult;
        }
    }

    // ================================================================== sink

    static final class RecordingSink implements ChatSink {
        final List<String> events = new CopyOnWriteArrayList<>();
        final List<ChatFormatter.Formatted> replies = new CopyOnWriteArrayList<>();
        final List<Boolean> stepLimited = new CopyOnWriteArrayList<>();
        final List<ChatFailure> failures = new CopyOnWriteArrayList<>();
        final List<String> failureDetails = new CopyOnWriteArrayList<>();
        final CountDownLatch done = new CountDownLatch(1);
        volatile boolean online = true;

        @Override
        public void progress(Phase phase, String detail) {
            events.add(phase + ":" + detail);
        }

        @Override
        public void reply(ChatFormatter.Formatted reply, boolean limited) {
            replies.add(reply);
            stepLimited.add(limited);
            done.countDown();
        }

        @Override
        public void failure(ChatFailure kind, String detail) {
            failures.add(kind);
            failureDetails.add(detail);
            done.countDown();
        }

        @Override
        public boolean online() {
            return online;
        }

        boolean await(long ms) {
            try {
                return done.await(ms, TimeUnit.MILLISECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        }

        String replyText() {
            return replies.isEmpty() ? null : replies.get(0).joined();
        }
    }

    // ================================================================== rig

    /** The real core and gateway (with test tools), a chat service over its engine, and a scripted provider. */
    static final class ChatRig implements AutoCloseable {
        final TestSupport.Harness h;
        final ScriptedProvider provider = new ScriptedProvider();
        final TestClock clock = new TestClock(1_700_000_000_000L);
        final ChatService chat;
        final List<String> problems = new ArrayList<>();
        final List<String> warnings = new ArrayList<>();

        private ChatRig(Object[] coreOverrides, Object[] chatOverrides) {
            h = TestSupport.Harness.start(coreOverrides);
            ChatSettings settings = settings(problems, warnings, chatOverrides);
            chat = new ChatService(settings, h.core.engine(), h.core.audit(), UmcpLogger.silent(), clock,
                    () -> List.of(h.core.credentials().current().endpointId()), ps -> provider);
        }

        /** A rig with the default test core and the given dotted chat settings, e.g. {@code "chat.limits.max-steps", 2}. */
        static ChatRig of(Object... chatOverrides) {
            return new ChatRig(new Object[0], chatOverrides);
        }

        /** A rig with extra core settings (tool groups and so on). */
        static ChatRig with(Object[] coreOverrides, Object... chatOverrides) {
            return new ChatRig(coreOverrides, chatOverrides);
        }

        static ChatSettings settings(List<String> problems, List<String> warnings, Object... overrides) {
            List<Object> all = new ArrayList<>(List.of("chat.enabled", true, "chat.provider", "scripted",
                    "chat.providers.scripted.type", "openai-compatible", "chat.providers.scripted.base-url",
                    "http://127.0.0.1:9/v1", "chat.providers.scripted.model", "scripted-model",
                    "chat.limits.cooldown-seconds", 0, "chat.limits.requests-per-minute", 0,
                    "chat.limits.max-concurrent-requests", 8));
            all.addAll(List.of(overrides));
            return ChatSettings.parse(ConfigSource.ofMap(TestSupport.cfg(all.toArray())), n -> null, problems,
                    warnings);
        }

        ChatService.Request request(String playerId, String name, String prompt, RecordingSink sink) {
            return new ChatService.Request(playerId, name, prompt, sink, group -> true);
        }

        /** Submits and waits for the reply or failure; returns the sink. */
        RecordingSink ask(String playerId, String name, String prompt) {
            RecordingSink sink = new RecordingSink();
            ChatService.Submission s = chat.submit(request(playerId, name, prompt, sink));
            if (!s.accepted()) {
                throw new AssertionError("not accepted: " + s);
            }
            if (!sink.await(15_000)) {
                throw new AssertionError("no reply or failure within 15 s; events=" + sink.events);
            }
            waitIdle();
            return sink;
        }

        void waitIdle() {
            long end = System.currentTimeMillis() + 5000;
            while (chat.status().running() > 0 && System.currentTimeMillis() < end) {
                try {
                    Thread.sleep(10);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
        }

        @Override
        public void close() {
            chat.close();
            h.close();
        }
    }

    // ================================================================== mock provider API server

    /**
     * A local HTTP server that records requests and answers with scripted replies. It replicates the documented
     * wire format only; it is not a provider.
     */
    static final class MockApiServer implements AutoCloseable {
        record Seen(String method, String path, String query, Map<String, String> headers, String body) {
            Map<String, Object> json() {
                try {
                    return Json.asObject(Json.parse(body));
                } catch (JsonException e) {
                    throw new AssertionError("request body is not JSON: " + body, e);
                }
            }

            String header(String name) {
                return headers.get(name.toLowerCase(Locale.ROOT));
            }
        }

        record Reply(int status, Map<String, String> headers, String body, long delayMs) {
        }

        final HttpServer server;
        final List<Seen> seen = new CopyOnWriteArrayList<>();
        private final Deque<Reply> replies = new ConcurrentLinkedDeque<>();

        MockApiServer() {
            try {
                server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            } catch (IOException e) {
                throw new IllegalStateException(e);
            }
            server.createContext("/", ex -> {
                byte[] body;
                try (InputStream in = ex.getRequestBody()) {
                    body = in.readAllBytes();
                }
                Map<String, String> headers = new HashMap<>();
                ex.getRequestHeaders().forEach((k, v) -> headers.put(k.toLowerCase(Locale.ROOT), v.get(0)));
                seen.add(new Seen(ex.getRequestMethod(), ex.getRequestURI().getPath(),
                        ex.getRequestURI().getRawQuery(), headers, new String(body, StandardCharsets.UTF_8)));
                Reply reply = replies.pollFirst();
                if (reply == null) {
                    reply = new Reply(500, Map.of(), "{\"error\":{\"message\":\"no reply scripted\"}}", 0);
                }
                if (reply.delayMs() > 0) {
                    try {
                        Thread.sleep(reply.delayMs());
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                }
                byte[] out = reply.body().getBytes(StandardCharsets.UTF_8);
                ex.getResponseHeaders().set("Content-Type", "application/json");
                reply.headers().forEach((k, v) -> ex.getResponseHeaders().set(k, v));
                try {
                    ex.sendResponseHeaders(reply.status(), out.length == 0 ? -1 : out.length);
                    if (out.length > 0) {
                        ex.getResponseBody().write(out);
                    }
                } catch (IOException ignored) {
                    // the client gave up (timeout test)
                } finally {
                    ex.close();
                }
            });
            server.start();
        }

        String base() {
            return "http://127.0.0.1:" + server.getAddress().getPort();
        }

        void reply(int status, String body, String... headerPairs) {
            Map<String, String> h = new HashMap<>();
            for (int i = 0; i + 1 < headerPairs.length; i += 2) {
                h.put(headerPairs[i], headerPairs[i + 1]);
            }
            replies.addLast(new Reply(status, h, body, 0));
        }

        void replyJson(Object json) {
            reply(200, Json.write(json));
        }

        void replyAfter(long delayMs, int status, String body) {
            replies.addLast(new Reply(status, Map.of(), body, delayMs));
        }

        @Override
        public void close() {
            server.stop(0);
        }
    }
}
