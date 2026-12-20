package vn.uiacat.umcp.core.json;

/** Thrown when a JSON document is malformed. The message never echoes document content. */
public final class JsonException extends Exception {
    private static final long serialVersionUID = 1L;

    public JsonException(String message) {
        super(message);
    }
}
