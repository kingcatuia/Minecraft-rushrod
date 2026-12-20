package vn.uiacat.umcp.core.mcp;

/** A protocol-level failure that becomes a JSON-RPC error response (as opposed to a tool error inside a result). */
final class RpcError extends Exception {
    private static final long serialVersionUID = 1L;

    private final int code;
    private final transient Object data;

    RpcError(int code, String message) {
        this(code, message, null);
    }

    RpcError(int code, String message, Object data) {
        super(message);
        this.code = code;
        this.data = data;
    }

    int code() {
        return code;
    }

    Object data() {
        return data;
    }
}
