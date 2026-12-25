package vn.uiacat.umcp.core.mcp;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import vn.uiacat.umcp.core.Metrics;
import vn.uiacat.umcp.core.Text;
import vn.uiacat.umcp.core.UmcpLogger;
import vn.uiacat.umcp.core.auth.CredentialService;
import vn.uiacat.umcp.core.json.Json;
import vn.uiacat.umcp.core.json.JsonException;
import vn.uiacat.umcp.core.security.AuditLog;
import vn.uiacat.umcp.core.security.TokenBucketLimiter;
import vn.uiacat.umcp.core.spi.AdminNotifier;
import vn.uiacat.umcp.core.spi.GameThread;

/**
 * Transport-independent MCP server logic: JSON-RPC parsing, protocol negotiation for both protocol eras,
 * {@code tools/list} and {@code tools/call} (validation, approvals, rate limits, execution).
 *
 * <p>The transport has already authenticated the request; the engine only trusts the {@code generation} it was
 * given and re-checks it against the credential service so that a credential change during processing cuts the
 * request off.
 */
public final class McpEngine {
    private final ServerIdentity identity;
    private final ToolRegistry tools;
    private final SessionManager sessions;
    private final PendingActionManager pending;
    private final CredentialService credentials;
    private final GameThread gameThread;
    private final AdminNotifier notifier;
    private final AuditLog audit;
    private final UmcpLogger log;
    private final Metrics metrics;

    private volatile EngineConfig config = EngineConfig.defaults();
    private volatile TokenBucketLimiter toolLimiter;
    private volatile Semaphore slots;

    /**
     * Who is calling a tool. {@code adminApproval} is true for external MCP clients, whose calls into a group that
     * requires confirmation wait for an admin. It is false for AI Chat: the AI runs the tool directly and is limited
     * only by the enabled groups and by {@code access}.
     */
    private record Caller(String clientIp, String sessionId, long generation, ToolAccess access,
                          boolean adminApproval) {
    }

    public McpEngine(ServerIdentity identity, ToolRegistry tools, SessionManager sessions,
                     PendingActionManager pending, CredentialService credentials, GameThread gameThread,
                     AdminNotifier notifier, AuditLog audit, UmcpLogger log, Metrics metrics) {
        this.identity = identity;
        this.tools = tools;
        this.sessions = sessions;
        this.pending = pending;
        this.credentials = credentials;
        this.gameThread = gameThread;
        this.notifier = notifier;
        this.audit = audit;
        this.log = log;
        this.metrics = metrics;
        configure(EngineConfig.defaults());
    }

    public void configure(EngineConfig newConfig) {
        this.config = newConfig;
        this.toolLimiter = new TokenBucketLimiter(newConfig.toolCallsPerMinute(),
                Math.max(5, Math.min(30, newConfig.toolCallsPerMinute())));
        this.slots = new Semaphore(Math.max(1, newConfig.maxConcurrentTools()), true);
    }

    public EngineConfig config() {
        return config;
    }

    public ServerIdentity identity() {
        return identity;
    }

    // ================================================================== entry points

    /** Handles one POST of the Streamable HTTP transport (either protocol era). */
    public McpReply handlePost(McpRequest req) {
        McpReply stale = staleCheck(req);
        if (stale != null) {
            return stale;
        }
        Map<String, Object> msg;
        try {
            Object parsed = Json.parse(req.body());
            if (!(parsed instanceof Map)) {
                return bodyError(JsonRpc.INVALID_REQUEST,
                        "Body must be a single JSON-RPC request or notification object");
            }
            msg = Json.asObject(parsed);
        } catch (JsonException e) {
            return bodyError(JsonRpc.PARSE_ERROR, "Parse error");
        }
        String method = Json.asString(msg.get("method"));
        boolean hasId = msg.containsKey("id");
        if (method == null) {
            if (hasId && (msg.containsKey("result") || msg.containsKey("error"))) {
                return McpReply.accepted(); // a client response: the server never sends requests
            }
            return bodyError(JsonRpc.INVALID_REQUEST, "Body must be a single JSON-RPC request or notification object");
        }
        boolean modern = !"initialize".equals(method)
                && (ProtocolVersions.isModern(req.protocolHeader()) || "server/discover".equals(method)
                || hasModernEnvelope(msg));
        return modern ? handleModern(req, msg, method, hasId) : handleLegacy(req, msg, method, hasId, null);
    }

    /**
     * Handles one POST to the {@code messages} endpoint of the legacy HTTP+SSE transport. Requests are answered
     * asynchronously over the session's event stream; the POST itself only gets {@code 202 Accepted}.
     */
    public McpReply handleSseMessage(McpRequest req, SessionManager.Session session, Executor async) {
        McpReply stale = staleCheck(req);
        if (stale != null) {
            return stale;
        }
        Map<String, Object> msg;
        try {
            Object parsed = Json.parse(req.body());
            if (!(parsed instanceof Map)) {
                return bodyError(JsonRpc.INVALID_REQUEST, "Body must be a single JSON-RPC message object");
            }
            msg = Json.asObject(parsed);
        } catch (JsonException e) {
            return bodyError(JsonRpc.PARSE_ERROR, "Parse error");
        }
        String method = Json.asString(msg.get("method"));
        boolean hasId = msg.containsKey("id");
        if (method == null) {
            if (hasId && (msg.containsKey("result") || msg.containsKey("error"))) {
                return McpReply.accepted();
            }
            return bodyError(JsonRpc.INVALID_REQUEST, "Body must be a single JSON-RPC message object");
        }
        if (!hasId) {
            return handleLegacy(req, msg, method, false, session);
        }
        final String m = method;
        try {
            async.execute(() -> {
                McpReply reply = handleLegacy(req, msg, m, true, session);
                if (credentials.generation() != req.generation() || reply.body() == null) {
                    return; // credentials changed meanwhile: the session is dead, send nothing
                }
                SseSink sink = session.sink();
                if (sink != null) {
                    sink.send("message", reply.body());
                }
            });
        } catch (RejectedExecutionException e) {
            return McpReply.json(503, JsonRpc.error(msg.get("id"), JsonRpc.INTERNAL_ERROR, "Server busy", null));
        }
        return McpReply.accepted();
    }

    /** The tools an AI client can currently see (enabled groups). */
    public List<Object> listedTools() {
        return tools.describeVisible();
    }

    // ================================================================== modern era (2026-07-28, stateless)

    private McpReply handleModern(McpRequest req, Map<String, Object> msg, String method, boolean hasId) {
        if (!hasId) {
            if (!ProtocolVersions.isModern(req.protocolHeader())) {
                return unsupportedVersion(null, req.protocolHeader() == null ? "" : req.protocolHeader());
            }
            return McpReply.accepted();
        }
        Object id = normalizeId(msg.get("id"));
        if (id == null || !"2.0".equals(msg.get("jsonrpc"))
                || (msg.get("params") != null && !(msg.get("params") instanceof Map))) {
            return bodyError(JsonRpc.INVALID_REQUEST, "Body must be a single JSON-RPC request or notification object");
        }
        Map<String, Object> params = Json.asObject(msg.get("params"));
        if (req.duplicateRoutingHeader()) {
            return modernError(id, JsonRpc.HEADER_MISMATCH, "An Mcp-* routing header appears more than once", null);
        }
        Map<String, Object> meta = params == null ? null : Json.asObject(params.get("_meta"));
        if (meta == null) {
            return modernError(id, JsonRpc.INVALID_PARAMS, "params._meta must be an object carrying the required '"
                    + ProtocolVersions.META_PROTOCOL_VERSION + "' and '" + ProtocolVersions.META_CLIENT_CAPABILITIES
                    + "' envelope keys", null);
        }
        List<String> missing = new ArrayList<>();
        for (String key : List.of(ProtocolVersions.META_PROTOCOL_VERSION, ProtocolVersions.META_CLIENT_CAPABILITIES)) {
            if (!meta.containsKey(key)) {
                missing.add(key);
            }
        }
        if (!missing.isEmpty()) {
            return modernError(id, JsonRpc.INVALID_PARAMS,
                    "params._meta is missing the required envelope key(s): " + String.join(", ", missing), null);
        }
        Object envelopeVersion = meta.get(ProtocolVersions.META_PROTOCOL_VERSION);
        if (req.protocolHeader() == null || !req.protocolHeader().equals(envelopeVersion)) {
            return modernError(id, JsonRpc.HEADER_MISMATCH,
                    "MCP-Protocol-Version header does not match the request envelope's protocol version", null);
        }
        if (!method.equals(req.methodHeader())) {
            return modernError(id, JsonRpc.HEADER_MISMATCH, "Mcp-Method header does not match the request body's method",
                    null);
        }
        if ("tools/call".equals(method)) {
            Object name = params.get("name");
            if (name != null && !name.equals(req.nameHeader())) {
                return modernError(id, JsonRpc.HEADER_MISMATCH,
                        "Mcp-Name header does not match the request body's 'name' parameter", null);
            }
        }
        if (!(envelopeVersion instanceof String)) {
            return modernError(id, JsonRpc.INVALID_PARAMS, "the protocol-version envelope value must be a string", null);
        }
        if (!ProtocolVersions.isModern((String) envelopeVersion)) {
            return unsupportedVersion(id, (String) envelopeVersion);
        }

        try {
            Map<String, Object> result;
            switch (method) {
                case "server/discover":
                    result = discoverResult();
                    break;
                case "tools/list":
                    result = listResult(true);
                    break;
                case "tools/call":
                    result = callTool(new Caller(req.clientIp(), null, req.generation(), ToolAccess.all(), true),
                            params);
                    break;
                default:
                    return modernError(id, JsonRpc.METHOD_NOT_FOUND, "Method not found", null);
            }
            result.putIfAbsent("resultType", "complete");
            result.put("_meta", Json.obj(ProtocolVersions.META_SERVER_INFO, identity.toMap()));
            return McpReply.json(200, JsonRpc.result(id, result));
        } catch (RpcError e) {
            return modernError(id, e.code(), e.getMessage(), e.data());
        } catch (RuntimeException e) {
            log.error("Unexpected error while handling " + method, e);
            return modernError(id, JsonRpc.INTERNAL_ERROR, "Internal server error", null);
        }
    }

    private Map<String, Object> discoverResult() {
        Map<String, Object> result = Json.obj(
                "resultType", "complete",
                "supportedVersions", new ArrayList<Object>(ProtocolVersions.MODERN),
                "capabilities", capabilities(),
                "ttlMs", config.listTtlMs(),
                "cacheScope", "private");
        if (identity.instructions() != null) {
            result.put("instructions", identity.instructions());
        }
        return result;
    }

    private McpReply unsupportedVersion(Object id, String requested) {
        Map<String, Object> data = Json.obj("supported", new ArrayList<Object>(ProtocolVersions.MODERN),
                "requested", requested);
        return modernError(id, JsonRpc.UNSUPPORTED_PROTOCOL_VERSION, "Unsupported protocol version", data);
    }

    private static McpReply modernError(Object id, int code, String message, Object data) {
        return McpReply.json(JsonRpc.modernHttpStatus(code), JsonRpc.error(id, code, message, data));
    }

    // ================================================================== handshake era (2024-11-05 .. 2025-11-25)

    private McpReply handleLegacy(McpRequest req, Map<String, Object> msg, String method, boolean hasId,
                                  SessionManager.Session preResolved) {
        if (!hasId) {
            SessionManager.Session s = resolveSession(req, preResolved);
            if (s == null) {
                return sessionProblem(req, preResolved);
            }
            if ("notifications/initialized".equals(method)) {
                s.markInitialized();
            }
            return McpReply.accepted();
        }
        Object id = normalizeId(msg.get("id"));
        if (id == null || !"2.0".equals(msg.get("jsonrpc"))
                || (msg.get("params") != null && !(msg.get("params") instanceof Map))) {
            return bodyError(JsonRpc.INVALID_REQUEST, "Invalid JSON-RPC request");
        }
        Map<String, Object> params = Json.asObject(msg.get("params"));

        if ("initialize".equals(method)) {
            return initialize(req, id, params, preResolved);
        }
        SessionManager.Session session = resolveSession(req, preResolved);
        if (session == null) {
            return sessionProblem(req, preResolved);
        }
        if (req.protocolHeader() != null && !ProtocolVersions.isHandshake(req.protocolHeader())) {
            return McpReply.json(400, JsonRpc.error(id, JsonRpc.INVALID_REQUEST,
                    "Unsupported MCP-Protocol-Version: " + Text.sanitize(req.protocolHeader(), 40),
                    Json.obj("supported", new ArrayList<Object>(ProtocolVersions.HANDSHAKE))));
        }
        try {
            Map<String, Object> result;
            switch (method) {
                case "ping":
                    result = new LinkedHashMap<>();
                    break;
                case "tools/list":
                    result = listResult(false);
                    break;
                case "tools/call":
                    result = callTool(new Caller(req.clientIp(), session.id(), req.generation(), ToolAccess.all(), true),
                            params == null ? new LinkedHashMap<>() : params);
                    break;
                default:
                    return McpReply.json(200, JsonRpc.error(id, JsonRpc.METHOD_NOT_FOUND, "Method not found", null));
            }
            return McpReply.json(200, JsonRpc.result(id, result));
        } catch (RpcError e) {
            return McpReply.json(200, JsonRpc.error(id, e.code(), e.getMessage(), e.data()));
        } catch (RuntimeException e) {
            log.error("Unexpected error while handling " + method, e);
            return McpReply.json(200, JsonRpc.error(id, JsonRpc.INTERNAL_ERROR, "Internal server error", null));
        }
    }

    private McpReply initialize(McpRequest req, Object id, Map<String, Object> params,
                                SessionManager.Session preResolved) {
        String requested = params == null ? null : Json.asString(params.get("protocolVersion"));
        if (requested == null) {
            return McpReply.json(400, JsonRpc.error(id, JsonRpc.INVALID_PARAMS,
                    "initialize needs params.protocolVersion", null));
        }
        Map<String, Object> clientInfo = Json.asObject(params.get("clientInfo"));
        String clientName = clientInfo == null ? "unknown" : Text.sanitize(Json.asString(clientInfo.get("name")), 80);
        String clientVersion = clientInfo == null ? "" : Text.sanitize(Json.asString(clientInfo.get("version")), 40);
        String negotiated = ProtocolVersions.negotiateHandshake(requested);

        SessionManager.Session session = preResolved;
        if (session == null) {
            session = sessions.create(req.generation(), negotiated, clientName, clientVersion, req.clientIp());
            audit.record("session.created", Json.obj("client", clientName, "clientVersion", clientVersion,
                    "protocol", negotiated, "ip", req.clientIp()));
        } else {
            session.negotiated(negotiated, clientName, clientVersion);
        }
        Map<String, Object> result = Json.obj(
                "protocolVersion", negotiated,
                "capabilities", capabilities(),
                "serverInfo", identity.toMap());
        if (identity.instructions() != null) {
            result.put("instructions", identity.instructions());
        }
        McpReply reply = McpReply.json(200, JsonRpc.result(id, result));
        return preResolved == null ? reply.withSession(session.id()) : reply;
    }

    /** The session a handshake-era request belongs to, or null if it has none that is still valid. */
    private SessionManager.Session resolveSession(McpRequest req, SessionManager.Session preResolved) {
        if (preResolved != null) {
            // legacy SSE: the transport already looked the session up; re-validate its credential generation
            return preResolved.generation() == credentials.generation() ? preResolved : null;
        }
        return sessions.get(req.sessionId(), credentials.generation());
    }

    /** Why a request has no usable session: 400 if it sent none, 404 if the one it sent is gone. */
    private McpReply sessionProblem(McpRequest req, SessionManager.Session preResolved) {
        if (preResolved == null && req.sessionId() == null) {
            return McpReply.json(400, JsonRpc.error(null, JsonRpc.INVALID_REQUEST,
                    "Missing Mcp-Session-Id header. Send initialize first.", null));
        }
        return McpReply.json(404, JsonRpc.error(null, JsonRpc.SESSION_NOT_FOUND,
                "Session not found. Reconnect and initialize again.", null));
    }

    // ================================================================== shared pieces

    private Map<String, Object> capabilities() {
        return Json.obj("tools", Json.obj("listChanged", Boolean.FALSE));
    }

    private Map<String, Object> listResult(boolean modern) {
        Map<String, Object> result = Json.obj("tools", tools.describeVisible());
        if (modern) {
            result.put("resultType", "complete");
            result.put("ttlMs", config.listTtlMs());
            result.put("cacheScope", "private");
        }
        return result;
    }

    private Map<String, Object> callTool(Caller caller, Map<String, Object> params) throws RpcError {
        String name = params == null ? null : Json.asString(params.get("name"));
        if (name == null) {
            throw new RpcError(JsonRpc.INVALID_PARAMS, "params.name must be a string");
        }
        Object rawArgs = params.get("arguments");
        if (rawArgs != null && !(rawArgs instanceof Map)) {
            throw new RpcError(JsonRpc.INVALID_PARAMS, "params.arguments must be an object");
        }
        Map<String, Object> args = new LinkedHashMap<>();
        if (rawArgs != null) {
            args.putAll(Json.asObject(rawArgs));
        }
        ToolPolicy policy = tools.policy();
        Tool tool = tools.find(name)
                .filter(t -> policy.enabled(t.group()) && caller.access().allows(t.group())).orElse(null);
        if (tool == null) {
            throw new RpcError(JsonRpc.INVALID_PARAMS, "Unknown tool: " + Text.sanitize(name, 80));
        }
        return invoke(caller, tool, policy, args).result().toMap(config.maxResultChars());
    }

    /** Runs one tool call through the full pipeline and audits it. Never throws. */
    private Outcome invoke(Caller caller, Tool tool, ToolPolicy policy, Map<String, Object> args) {
        metrics.toolCalls.increment();
        long started = System.nanoTime();
        Outcome outcome = execute(caller, tool, policy, args);
        long ms = (System.nanoTime() - started) / 1_000_000L;
        if (outcome.result().isError()) {
            metrics.toolErrors.increment();
        }
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("tool", tool.name());
        fields.put("group", tool.group());
        fields.put("status", outcome.status());
        fields.put("ms", ms);
        fields.put("origin", caller.clientIp());
        fields.put("args", Text.truncate(Json.write(args), 300));
        audit.record("tool.call", fields);
        return outcome;
    }

    private record Outcome(ToolResult result, String status) {
    }

    // ================================================================== in-process entry (AI Chat)

    /** Which tool groups a caller may use, on top of the server-wide {@link ToolPolicy}. */
    public interface ToolAccess {
        boolean allows(String group);

        static ToolAccess all() {
            return group -> true;
        }
    }

    /** Result of running a tool in-process: the tool's result plus the status that was written to the audit log. */
    public record ToolRun(ToolResult result, String status) {
    }

    /** The tools {@code access} may use right now (enabled groups only). */
    public List<Tool> toolsFor(ToolAccess access) {
        List<Tool> out = new ArrayList<>();
        for (Tool t : tools.visible()) {
            if (access.allows(t.group())) {
                out.add(t);
            }
        }
        return out;
    }

    /**
     * Runs a tool for an in-process caller (AI Chat) through the same pipeline as {@code tools/call}, with one
     * difference: there is no admin approval. A valid call runs at once. What it may do is still limited by the
     * enabled groups, by {@code access} (the player's permissions), by argument validation, by the tool's own hard
     * limits, by the rate limit and the concurrency limit, and it is audited.
     *
     * @param origin a label such as {@code chat:Steve}; shown in the audit log
     */
    public ToolRun runTool(String origin, String toolName, Map<String, Object> arguments, ToolAccess access) {
        ToolPolicy policy = tools.policy();
        Tool tool = tools.find(toolName)
                .filter(t -> policy.enabled(t.group()) && access.allows(t.group())).orElse(null);
        if (tool == null) {
            return new ToolRun(ToolResult.error("Unknown tool: " + Text.sanitize(toolName, 80)), "unknown-tool");
        }
        Caller caller = new Caller(origin, "chat", credentials.generation(), access, false);
        Outcome o = invoke(caller, tool, policy, new LinkedHashMap<>(arguments));
        return new ToolRun(o.result(), o.status());
    }

    private Outcome execute(Caller caller, Tool tool, ToolPolicy policy, Map<String, Object> args) {
        if (!toolLimiter.tryAcquire("calls")) {
            metrics.rateLimited.increment();
            return new Outcome(ToolResult.error("Rate limit reached. Slow down and try again in a few seconds."),
                    "rate-limited");
        }
        boolean needsApproval = caller.adminApproval() && policy.requiresConfirmation(tool.group());
        String confirmationId = null;
        if (needsApproval && args.containsKey(ToolRegistry.CONFIRMATION_ARGUMENT)) {
            Object c = args.remove(ToolRegistry.CONFIRMATION_ARGUMENT);
            if (c != null && !(c instanceof String)) {
                return new Outcome(ToolResult.error("confirmation_id must be a string."), "invalid");
            }
            confirmationId = (String) c;
        }
        List<String> problems = SchemaValidator.validate(tool.inputSchema(), args);
        if (!problems.isEmpty()) {
            return new Outcome(ToolResult.error("Invalid arguments: " + String.join("; ", problems)), "invalid");
        }

        ToolContext ctx = new ToolContext(gameThread, config.toolTimeoutMs(), caller.clientIp(),
                caller.sessionId(), log);
        if (needsApproval) {
            // What no approval could make succeed is refused first: an admin is never asked about it.
            try {
                tool.precheck(ctx, args);
            } catch (ToolException e) {
                return new Outcome(ToolResult.error(e.getMessage()), "refused");
            } catch (Exception e) {
                log.error("Tool " + tool.name() + " failed while checking a call", e);
                return new Outcome(ToolResult.error("The tool failed unexpectedly (details are in the server log)."),
                        "error");
            }
            String hash = PendingActionManager.hashArguments(args);
            if (confirmationId == null || confirmationId.isBlank()) {
                PendingActionManager.Requested r = pending.request(tool.name(), tool.group(), args,
                        Text.truncate(Json.write(args), 200), caller.clientIp(), caller.generation());
                if (r.tooMany()) {
                    return new Outcome(ToolResult.error(
                            "NOT EXECUTED. Too many approvals are already waiting for an admin. Try again later."),
                            "approval-queue-full");
                }
                PendingActionManager.Pending p = r.pending();
                long ttl = pending.ttl().toSeconds();
                if (r.created()) {
                    audit.record("approval.requested", Json.obj("id", p.id(), "tool", tool.name(),
                            "ip", caller.clientIp()));
                    try {
                        notifier.confirmationRequested(p.id(), tool.name(), p.argsPreview(), caller.clientIp(), ttl);
                    } catch (RuntimeException e) {
                        log.error("Could not notify admins about a pending approval", e);
                    }
                }
                return new Outcome(ToolResult.error("NOT EXECUTED. This action needs approval from a server admin. "
                        + "Approval id: " + p.id() + ". An admin must run /umcp confirm " + p.id()
                        + " in the game within " + ttl + " seconds. After that, call this tool again with exactly the "
                        + "same arguments plus confirmation_id=\"" + p.id()
                        + "\". Do not retry before the admin has approved."), "approval-required");
            }
            PendingActionManager.ConsumeResult cr = pending.consume(confirmationId, tool.name(), hash,
                    caller.generation());
            switch (cr) {
                case OK:
                    audit.record("approval.used", Json.obj("id", confirmationId, "tool", tool.name()));
                    break;
                case NOT_APPROVED_YET:
                    return new Outcome(ToolResult.error("NOT EXECUTED. An admin has not approved approval id "
                            + Text.sanitize(confirmationId, 20) + " yet. Ask them to run /umcp confirm "
                            + Text.sanitize(confirmationId, 20) + " in the game, then retry."), "approval-pending");
                case DENIED:
                    return new Outcome(ToolResult.error("NOT EXECUTED. An admin denied this action."),
                            "approval-denied");
                case EXPIRED:
                    return new Outcome(ToolResult.error("NOT EXECUTED. The approval expired. Call the tool again "
                            + "without confirmation_id to request a new approval."), "approval-expired");
                case MISMATCH:
                    return new Outcome(ToolResult.error("NOT EXECUTED. That approval id belongs to a different tool "
                            + "call. The arguments must be identical to the approved request."), "approval-mismatch");
                default:
                    return new Outcome(ToolResult.error("NOT EXECUTED. Unknown or expired approval id. Call the tool "
                            + "again without confirmation_id to request a new approval."), "approval-unknown");
            }
        }

        Semaphore gate = slots;
        try {
            if (!gate.tryAcquire(1500, TimeUnit.MILLISECONDS)) {
                return new Outcome(ToolResult.error("The server is busy right now. Try again shortly."), "busy");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new Outcome(ToolResult.error("The request was interrupted."), "interrupted");
        }
        try {
            ToolResult result = tool.call(ctx, args);
            if (result == null) {
                return new Outcome(ToolResult.error("The tool returned no result."), "error");
            }
            return new Outcome(result, result.isError() ? "error" : "ok");
        } catch (ToolException e) {
            return new Outcome(ToolResult.error(e.getMessage()), "error");
        } catch (Exception e) {
            log.error("Tool " + tool.name() + " failed", e);
            return new Outcome(ToolResult.error("The tool failed unexpectedly (details are in the server log)."),
                    "error");
        } finally {
            gate.release();
        }
    }

    // ================================================================== small helpers

    private McpReply staleCheck(McpRequest req) {
        if (req.generation() != credentials.generation()) {
            return McpReply.json(401, JsonRpc.error(null, JsonRpc.INVALID_REQUEST,
                    "The credentials changed. Reconnect with the new credentials.", null));
        }
        return null;
    }

    private static McpReply bodyError(int code, String message) {
        return McpReply.json(400, JsonRpc.error(null, code, message, null));
    }

    private static boolean hasModernEnvelope(Map<String, Object> msg) {
        Map<String, Object> params = Json.asObject(msg.get("params"));
        Map<String, Object> meta = params == null ? null : Json.asObject(params.get("_meta"));
        return meta != null && meta.containsKey(ProtocolVersions.META_PROTOCOL_VERSION);
    }

    /** Ids must be strings or integers; an integral JSON number such as {@code 1.0} is normalised to a long. */
    private static Object normalizeId(Object id) {
        if (id instanceof String) {
            return id;
        }
        if (id instanceof Number) {
            return Json.asLong(id);
        }
        return null;
    }
}
