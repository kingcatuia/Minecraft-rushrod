package vn.uiacat.umcp.core.mcp;

/** A tool failed in a way the AI client should be told about. The message is shown to the model, so keep it clean. */
public final class ToolException extends Exception {
    private static final long serialVersionUID = 1L;

    public ToolException(String message) {
        super(message);
    }

    public ToolException(String message, Throwable cause) {
        super(message, cause);
    }
}
