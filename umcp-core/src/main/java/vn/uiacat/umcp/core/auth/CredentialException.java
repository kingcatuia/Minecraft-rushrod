package vn.uiacat.umcp.core.auth;

/** A credential operation that could not be carried out. {@link #code()} lets adapters localize the message. */
public final class CredentialException extends Exception {
    private static final long serialVersionUID = 1L;

    public enum Code {
        /** The endpoint is fixed and active, so there is nothing to regenerate. */
        ENDPOINT_IS_FIXED,
        /** Nothing is currently active that could be revoked. */
        NOTHING_TO_REVOKE,
        /** The new credentials could not be written to disk; the old ones stay valid. */
        PERSIST_FAILED
    }

    private final Code code;

    public CredentialException(Code code, String message) {
        super(message);
        this.code = code;
    }

    public CredentialException(Code code, String message, Throwable cause) {
        super(message, cause);
        this.code = code;
    }

    public Code code() {
        return code;
    }
}
