package vn.uiacat.umcp.core.mcp;

import java.util.Map;
import vn.uiacat.umcp.core.json.Json;

/** JSON-RPC 2.0 envelopes and the error codes MCP uses. */
public final class JsonRpc {
    public static final int PARSE_ERROR = -32700;
    public static final int INVALID_REQUEST = -32600;
    public static final int METHOD_NOT_FOUND = -32601;
    public static final int INVALID_PARAMS = -32602;
    public static final int INTERNAL_ERROR = -32603;
    /** Modern era: an {@code Mcp-*} header disagrees with the body. */
    public static final int HEADER_MISMATCH = -32020;
    public static final int MISSING_CLIENT_CAPABILITY = -32021;
    public static final int UNSUPPORTED_PROTOCOL_VERSION = -32022;
    /** Handshake era: the {@code Mcp-Session-Id} is unknown, expired or was terminated. */
    public static final int SESSION_NOT_FOUND = -32001;

    private JsonRpc() {
    }

    public static Map<String, Object> result(Object id, Map<String, Object> result) {
        return Json.obj("jsonrpc", "2.0", "id", id, "result", result);
    }

    public static Map<String, Object> error(Object id, int code, String message, Object data) {
        Map<String, Object> err = Json.obj("code", (long) code, "message", message);
        if (data != null) {
            err.put("data", data);
        }
        return Json.obj("jsonrpc", "2.0", "id", id, "error", err);
    }

    /** HTTP status the modern era pairs with a JSON-RPC error code (every other code answers 200). */
    public static int modernHttpStatus(int code) {
        switch (code) {
            case PARSE_ERROR:
            case INVALID_REQUEST:
            case INVALID_PARAMS:
            case HEADER_MISMATCH:
            case MISSING_CLIENT_CAPABILITY:
            case UNSUPPORTED_PROTOCOL_VERSION:
                return 400;
            case METHOD_NOT_FOUND:
                return 404;
            default:
                return 200;
        }
    }

    /** A request id must be a string or an integer (MCP forbids null). */
    public static boolean isValidId(Object id) {
        return id instanceof String || id instanceof Long;
    }
}
