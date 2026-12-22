package vn.uiacat.umcp.core.chat;

import java.time.Clock;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.LongSupplier;
import java.util.function.Supplier;
import vn.uiacat.umcp.core.Text;
import vn.uiacat.umcp.core.UmcpLogger;
import vn.uiacat.umcp.core.chat.provider.AiProvider;
import vn.uiacat.umcp.core.chat.provider.AiProviderException;
import vn.uiacat.umcp.core.chat.provider.AiSession;
import vn.uiacat.umcp.core.chat.provider.AiStep;
import vn.uiacat.umcp.core.chat.provider.AiToolCall;
import vn.uiacat.umcp.core.chat.provider.AiToolOutput;
import vn.uiacat.umcp.core.chat.provider.AiToolSpec;
import vn.uiacat.umcp.core.chat.provider.ToolNames;
import vn.uiacat.umcp.core.mcp.McpEngine;
import vn.uiacat.umcp.core.mcp.Tool;
import vn.uiacat.umcp.core.mcp.ToolResult;
import vn.uiacat.umcp.core.security.AuditLog;

/**
 * In-game AI chat: takes a player's request, lets an AI provider answer it, and lets the model use the connector's
 * own MCP tools to act on the same server, in a loop, until it has an answer.
 *
 * <p>How it fits the rest of the plugin:
 * <ul>
 *   <li>The model's tool calls go through {@link McpEngine#runTool}, the same pipeline an external MCP client uses,
 *       except that nothing waits for an admin: a valid call runs at once. What the AI may do is exactly what is
 *       configured: the enabled tool groups, {@code chat.allowed-groups}, the player's own permissions, argument
 *       validation, each tool's hard limits, the rate and concurrency limits, and the audit log. Chat adds no
 *       shortcut and no extra permission; it can only narrow what the engine already allows.</li>
 *   <li>The Minecraft MCP endpoint and access token are not involved and never reach the provider: tools are called
 *       in-process. What goes to the provider is the player's text, the answers and the tool results.</li>
 *   <li>Everything blocking (provider HTTP, waiting for the game thread) happens on this service's own worker
 *       threads, never on the game thread.</li>
 * </ul>
 */
public final class ChatService implements AutoCloseable {
    /** Creates the adapter for a provider; tests plug in scripted providers here. */
    public interface ProviderFactory {
        AiProvider create(ProviderSettings settings);
    }

    public enum Outcome {
        ACCEPTED, DISABLED, NOT_CONFIGURED, EMPTY, TOO_LONG, ALREADY_RUNNING, COOLDOWN, RATE_LIMITED, BUSY
    }

    /** Result of {@link #submit}. {@code detail} is the configuration problem or the limit, where that applies. */
    public record Submission(Outcome outcome, long retryAfterSeconds, String detail) {
        public boolean accepted() {
            return outcome == Outcome.ACCEPTED;
        }
    }

    /** One player's request. {@code access} says which tool groups this player may use through the AI. */
    public record Request(String playerId, String playerName, String prompt, ChatSink sink,
                          McpEngine.ToolAccess access) {
    }

    public record Status(boolean enabled, String providerId, String providerType, String model, String keySource,
                         boolean keyPresent, String problem, int running, int conversations,
                         List<String> providers) {
    }

    private static final int MAX_CALLS_PER_STEP = 8;
    private static final int MAX_TOOLS = 100;

    private final McpEngine engine;
    private final AuditLog audit;
    private final UmcpLogger log;
    private final Clock clock;
    private final Supplier<List<String>> secrets;
    private final ProviderFactory factory;
    private final ConversationStore history;
    private final ExecutorService workers;

    private volatile ChatSettings settings;
    private volatile boolean enabled;
    private volatile String providerId = "";
    private volatile LongSupplier nanos = System::nanoTime;
    private final Map<String, AiProvider> providerCache = new HashMap<>();

    private final Map<String, Run> running = new HashMap<>();
    private final Map<String, Long> lastAcceptedMs = new HashMap<>();
    private final Map<String, ArrayDeque<Long>> recent = new HashMap<>();

    /**
     * @param secrets literal strings that must never be shown or sent to the provider (the current endpoint id...)
     */
    public ChatService(ChatSettings settings, McpEngine engine, AuditLog audit, UmcpLogger log, Clock clock,
                       Supplier<List<String>> secrets, ProviderFactory factory) {
        this.engine = engine;
        this.audit = audit;
        this.log = log;
        this.clock = clock;
        this.secrets = secrets;
        this.factory = factory;
        this.history = new ConversationStore(clock);
        AtomicInteger n = new AtomicInteger();
        this.workers = Executors.newCachedThreadPool(r -> {
            Thread t = new Thread(r, "umcp-chat-" + n.incrementAndGet());
            t.setDaemon(true);
            return t;
        });
        configure(settings);
    }

    /** Test hook: replaces the monotonic clock behind the total timeout, so tests need not wait for real time. */
    public void useNanoClock(LongSupplier clock) {
        this.nanos = clock;
    }

    // ------------------------------------------------------------------------------------------ configuration

    /** Applies (new) settings. The on/off state and the active provider are reset to what the settings say. */
    public synchronized void configure(ChatSettings s) {
        this.settings = s;
        this.enabled = s.enabled;
        this.providerId = s.providerId;
        this.providerCache.clear();
        history.configure(s.historyMaxTurns, s.historyMaxChars, Duration.ofMinutes(s.historyIdleMinutes));
    }

    public ChatSettings settings() {
        return settings;
    }

    public boolean enabled() {
        return enabled;
    }

    public void setEnabled(boolean on) {
        this.enabled = on;
    }

    /** @return {@code null} on success, otherwise why the provider cannot be selected */
    public synchronized String selectProvider(String id) {
        ProviderSettings ps = settings.providers.get(id);
        if (ps == null) {
            return "No provider named '" + Text.sanitize(id, 40) + "' is defined in chat.providers.";
        }
        providerId = id;
        return null;
    }

    public String providerId() {
        return providerId;
    }

    private String providerProblem(ChatSettings s) {
        if (providerId.isEmpty()) {
            return "no provider is selected (chat.provider)";
        }
        ProviderSettings ps = s.providers.get(providerId);
        if (ps == null) {
            return "provider '" + providerId + "' is not defined in chat.providers";
        }
        return ps.problem(keyRequired(ps));
    }

    private static boolean keyRequired(ProviderSettings ps) {
        return !"openai-compatible".equals(ps.type());
    }

    private synchronized AiProvider providerFor(ProviderSettings ps) {
        return providerCache.computeIfAbsent(ps.id(), k -> factory.create(ps));
    }

    public synchronized Status status() {
        ChatSettings s = settings;
        ProviderSettings ps = s.providers.get(providerId);
        return new Status(enabled, providerId, ps == null ? "" : ps.type(), ps == null ? "" : ps.model(),
                ps == null ? "none" : ps.keySource(), ps != null && ps.hasKey(), providerProblem(s),
                running.size(), history.conversations(), s.providerIds());
    }

    /**
     * Asks the provider's documented model-listing endpoint, which checks reachability and the API key for real.
     * Runs on a worker thread; the caller must not block the game thread on the result.
     */
    public CompletableFuture<AiProvider.ProbeResult> probe(String id) {
        ChatSettings s = settings;
        String pid = id == null || id.isBlank() ? providerId : id;
        ProviderSettings ps = s.providers.get(pid);
        if (ps == null) {
            return CompletableFuture.completedFuture(new AiProvider.ProbeResult(false, null,
                    "provider '" + Text.sanitize(pid, 40) + "' is not defined"));
        }
        String problem = ps.problem(keyRequired(ps));
        if (problem != null) {
            return CompletableFuture.completedFuture(new AiProvider.ProbeResult(false, null, problem));
        }
        AiProvider provider = providerFor(ps);
        Duration timeout = Duration.ofSeconds(Math.min(20, s.requestTimeoutSeconds));
        return CompletableFuture.supplyAsync(() -> provider.probe(timeout), workers)
                .exceptionally(e -> new AiProvider.ProbeResult(false, null, "the check failed unexpectedly"));
    }

    // ------------------------------------------------------------------------------------------ history

    /** Clears one player's own history. */
    public boolean clearHistory(String playerId) {
        return history.clear(playerId);
    }

    public int clearAllHistory() {
        return history.clearAll();
    }

    public int historyExchanges(String playerId) {
        return history.exchanges(playerId);
    }

    /** The player left: stop their request and (by config) forget their conversation. */
    public void playerLeft(String playerId) {
        cancel(playerId);
        if (settings.clearHistoryOnQuit) {
            history.clear(playerId);
        }
    }

    public synchronized boolean cancel(String playerId) {
        Run r = running.get(playerId);
        if (r == null) {
            return false;
        }
        r.cancel();
        return true;
    }

    /** Housekeeping for the maintenance timer. */
    public synchronized void sweep() {
        history.sweep();
        long now = clock.millis();
        for (Iterator<Long> it = lastAcceptedMs.values().iterator(); it.hasNext(); ) {
            if (now - it.next() > 3_600_000L) {
                it.remove();
            }
        }
        for (Iterator<ArrayDeque<Long>> it = recent.values().iterator(); it.hasNext(); ) {
            ArrayDeque<Long> q = it.next();
            while (!q.isEmpty() && now - q.peekFirst() >= 60_000L) {
                q.pollFirst();
            }
            if (q.isEmpty()) {
                it.remove();
            }
        }
    }

    @Override
    public synchronized void close() {
        for (Run r : new ArrayList<>(running.values())) {
            r.cancel();
        }
        workers.shutdownNow();
    }

    // ------------------------------------------------------------------------------------------ submitting

    /** Validates and limits a request and starts it on a worker thread. Never blocks. */
    public synchronized Submission submit(Request req) {
        ChatSettings s = settings;
        if (!enabled) {
            return new Submission(Outcome.DISABLED, 0, "");
        }
        String problem = providerProblem(s);
        if (problem != null) {
            return new Submission(Outcome.NOT_CONFIGURED, 0, problem);
        }
        String prompt = req.prompt() == null ? "" : req.prompt().strip();
        if (prompt.isEmpty()) {
            return new Submission(Outcome.EMPTY, 0, "");
        }
        if (prompt.codePointCount(0, prompt.length()) > s.maxPromptChars) {
            return new Submission(Outcome.TOO_LONG, 0, String.valueOf(s.maxPromptChars));
        }
        long now = clock.millis();
        if (running.containsKey(req.playerId())) {
            return new Submission(Outcome.ALREADY_RUNNING, 0, "");
        }
        Long last = lastAcceptedMs.get(req.playerId());
        if (last != null && s.cooldownSeconds > 0) {
            long wait = last + s.cooldownSeconds * 1000L - now;
            if (wait > 0) {
                return new Submission(Outcome.COOLDOWN, (wait + 999) / 1000, "");
            }
        }
        ArrayDeque<Long> window = recent.computeIfAbsent(req.playerId(), k -> new ArrayDeque<>());
        while (!window.isEmpty() && now - window.peekFirst() >= 60_000L) {
            window.pollFirst();
        }
        if (s.requestsPerMinute > 0 && window.size() >= s.requestsPerMinute) {
            long wait = window.peekFirst() + 60_000L - now;
            return new Submission(Outcome.RATE_LIMITED, Math.max(1, (wait + 999) / 1000), "");
        }
        if (running.size() >= s.maxConcurrentRequests) {
            return new Submission(Outcome.BUSY, 0, "");
        }
        ProviderSettings ps = s.providers.get(providerId);
        Run run = new Run(req, prompt, s, ps, providerFor(ps));
        running.put(req.playerId(), run);
        try {
            run.future = workers.submit(run);
        } catch (RejectedExecutionException e) {
            running.remove(req.playerId());
            return new Submission(Outcome.BUSY, 0, "");
        }
        lastAcceptedMs.put(req.playerId(), now);
        window.addLast(now);
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("player", SystemPrompt.displayName(req.playerName()));
        fields.put("provider", ps.id());
        fields.put("promptChars", prompt.length());
        audit.record("chat.request", fields);
        return new Submission(Outcome.ACCEPTED, 0, "");
    }

    // ------------------------------------------------------------------------------------------ one request

    private static final class CancelledException extends Exception {
        private static final long serialVersionUID = 1L;
    }

    /** The wall-clock budget of a request. */
    private final class Deadline {
        private final long endNanos;

        Deadline(long millis) {
            endNanos = nanos.getAsLong() + millis * 1_000_000L;
        }

        boolean expired() {
            return nanos.getAsLong() - endNanos > 0;
        }
    }

    private final class Run implements Runnable {
        final Request req;
        final String prompt;
        final ChatSettings s;
        final ProviderSettings ps;
        final AiProvider provider;
        volatile Future<?> future;
        volatile boolean cancelled;
        int rounds;
        int toolCalls;

        Run(Request req, String prompt, ChatSettings s, ProviderSettings ps, AiProvider provider) {
            this.req = req;
            this.prompt = prompt;
            this.s = s;
            this.ps = ps;
            this.provider = provider;
        }

        void cancel() {
            cancelled = true;
            Future<?> f = future;
            if (f != null) {
                f.cancel(true);
            }
        }

        @Override
        public void run() {
            long started = System.nanoTime();
            String status = "ok";
            try {
                execute();
            } catch (CancelledException e) {
                status = "cancelled";
            } catch (TimeoutException e) {
                status = "timeout";
                fail(ChatFailure.TOTAL_TIMEOUT, "The request took longer than " + s.totalTimeoutSeconds + " seconds.");
            } catch (AiProviderException e) {
                status = e.kind().name().toLowerCase(java.util.Locale.ROOT);
                if (e.kind() == AiProviderException.Kind.CANCELLED) {
                    status = "cancelled";
                } else {
                    // The sink writes the one log line for a failed request (in the server's language); logging it
                    // here as well printed every provider failure twice.
                    fail(failureOf(e.kind()), detailOf(e));
                }
            } catch (RuntimeException | Error e) {
                status = "internal";
                log.error("AI chat request of " + SystemPrompt.displayName(req.playerName()) + " crashed", e);
                fail(ChatFailure.INTERNAL, "An unexpected error happened (details are in the server log).");
            } finally {
                Map<String, Object> fields = new LinkedHashMap<>();
                fields.put("player", SystemPrompt.displayName(req.playerName()));
                fields.put("status", status);
                fields.put("rounds", rounds);
                fields.put("toolCalls", toolCalls);
                fields.put("ms", (System.nanoTime() - started) / 1_000_000L);
                try {
                    audit.record("chat.done", fields);
                } finally {
                    // only after the audit line is written: "idle" then means "fully finished"
                    synchronized (ChatService.this) {
                        running.remove(req.playerId(), this);
                    }
                }
            }
        }

        private void execute() throws AiProviderException, CancelledException, TimeoutException {
            Deadline deadline = new Deadline(s.totalTimeoutSeconds * 1000L);
            McpEngine.ToolAccess access = group -> s.groupAllowed(group) && req.access().allows(group);
            progress(ChatSink.Phase.THINKING, "");

            List<Tool> tools = engine.toolsFor(access);
            if (tools.size() > MAX_TOOLS) {
                log.warn("AI chat: " + tools.size() + " tools are available; only the first " + MAX_TOOLS
                        + " are offered to the model.");
                tools = tools.subList(0, MAX_TOOLS);
            }
            List<String> originals = new ArrayList<>();
            for (Tool t : tools) {
                originals.add(t.name());
            }
            ToolNames names = ToolNames.of(originals);
            List<AiToolSpec> specs = new ArrayList<>();
            for (Tool t : tools) {
                specs.add(new AiToolSpec(names.alias(t.name()), t.description(), t.inputSchema()));
            }
            List<String> secretList = secrets.get();
            AiProvider.Context ctx = new AiProvider.Context(
                    SystemPrompt.build(req.playerName(), s.systemPromptExtra, !specs.isEmpty()), specs,
                    history.turns(req.playerId()), s.maxOutputTokens,
                    Duration.ofSeconds(Math.min(s.requestTimeoutSeconds, s.totalTimeoutSeconds)));
            AiSession session = provider.open(ctx);

            checkAlive(deadline);
            AiStep step = session.start(prompt);
            String interim = "";
            boolean stepLimited = false;
            String origin = "chat:" + SystemPrompt.displayName(req.playerName());
            while (true) {
                checkAlive(deadline);
                if (!step.wantsTools()) {
                    break;
                }
                if (!step.text().isBlank()) {
                    interim = step.text();
                }
                if (rounds >= s.maxSteps) {
                    stepLimited = true;
                    break;
                }
                rounds++;
                List<AiToolOutput> outputs = runCalls(step.toolCalls(), names, access, origin, deadline, secretList);
                checkAlive(deadline);
                step = session.submit(outputs);
            }

            String text = step.text().isBlank() ? interim : step.text();
            if (step.finish() == AiStep.Finish.BLOCKED && text.isBlank()) {
                fail(ChatFailure.PROVIDER_BLOCKED, "The AI provider declined to answer this request.");
                return;
            }
            if (text.isBlank()) {
                fail(stepLimited ? ChatFailure.STEP_LIMIT : ChatFailure.EMPTY_ANSWER,
                        stepLimited ? "The AI needed more than " + s.maxSteps + " steps." : "The AI sent no answer.");
                return;
            }
            ChatFormatter.Formatted formatted = ChatFormatter.format(text, s.maxLineChars, s.maxLines, secretList);
            if (formatted.lines().isEmpty()) {
                fail(ChatFailure.EMPTY_ANSWER, "The AI sent no answer.");
                return;
            }
            checkAlive(deadline);
            history.append(req.playerId(), ChatFormatter.scrub(prompt, secretList),
                    ChatFormatter.plain(text, secretList));
            try {
                req.sink().reply(formatted, stepLimited);
            } catch (RuntimeException e) {
                log.debug("AI chat sink failed in reply: " + e);
            }
        }

        private List<AiToolOutput> runCalls(List<AiToolCall> calls, ToolNames names, McpEngine.ToolAccess access,
                                            String origin, Deadline deadline, List<String> secretList)
                throws CancelledException, TimeoutException {
            List<AiToolOutput> outputs = new ArrayList<>();
            int index = 0;
            for (AiToolCall call : calls) {
                checkAlive(deadline);
                if (index++ >= MAX_CALLS_PER_STEP) {
                    outputs.add(error(call, "Too many tool calls in one step; this one was skipped."));
                    continue;
                }
                String original = names.original(call.name());
                if (original == null) {
                    outputs.add(error(call, "Unknown tool: " + Text.sanitize(call.name(), 80)));
                    continue;
                }
                if (call.argumentsError() != null) {
                    outputs.add(error(call, call.argumentsError()));
                    continue;
                }
                progress(ChatSink.Phase.TOOL, original);
                toolCalls++;
                McpEngine.ToolRun run;
                try {
                    run = engine.runTool(origin, original, call.arguments(), access);
                } catch (RuntimeException e) {
                    log.error("AI chat tool " + original + " crashed", e);
                    outputs.add(error(call, "The tool failed unexpectedly."));
                    continue;
                }
                outputs.add(new AiToolOutput(call.id(), call.name(), toolText(run.result(), secretList),
                        run.result().isError()));
            }
            return outputs;
        }

        private AiToolOutput error(AiToolCall call, String message) {
            return new AiToolOutput(call.id(), call.name(), message, true);
        }

        private String toolText(ToolResult r, List<String> secretList) {
            String t = ChatFormatter.scrub(r.text() == null ? "" : r.text(), secretList);
            int max = s.maxToolResultChars;
            if (t.length() > max) {
                t = Text.cut(t, max) + "\n[output truncated at " + max + " characters]";
            }
            return t;
        }

        private boolean online() {
            try {
                return req.sink().online();
            } catch (RuntimeException e) {
                return false;
            }
        }

        private void checkAlive(Deadline deadline) throws CancelledException, TimeoutException {
            if (cancelled || Thread.currentThread().isInterrupted() || !online()) {
                throw new CancelledException();
            }
            if (deadline.expired()) {
                throw new TimeoutException();
            }
        }

        private void progress(ChatSink.Phase phase, String detail) {
            try {
                req.sink().progress(phase, detail);
            } catch (RuntimeException e) {
                log.debug("AI chat sink failed in progress: " + e);
            }
        }

        private void fail(ChatFailure kind, String detail) {
            if (cancelled || !online()) {
                return;
            }
            try {
                req.sink().failure(kind, detail);
            } catch (RuntimeException e) {
                log.debug("AI chat sink failed in failure: " + e);
            }
        }
    }

    private static ChatFailure failureOf(AiProviderException.Kind kind) {
        switch (kind) {
            case AUTH:
                return ChatFailure.PROVIDER_AUTH;
            case RATE_LIMIT:
                return ChatFailure.PROVIDER_RATE_LIMIT;
            case TIMEOUT:
                return ChatFailure.PROVIDER_TIMEOUT;
            case NETWORK:
                return ChatFailure.PROVIDER_NETWORK;
            case BLOCKED:
                return ChatFailure.PROVIDER_BLOCKED;
            case CONFIG:
                return ChatFailure.PROVIDER_CONFIG;
            default:
                return ChatFailure.PROVIDER_ERROR;
        }
    }

    private static String detailOf(AiProviderException e) {
        if (e.kind() == AiProviderException.Kind.RATE_LIMIT && e.retryAfterSeconds() > 0) {
            return e.getMessage() + " Retry in about " + e.retryAfterSeconds() + " s.";
        }
        return e.getMessage();
    }
}
