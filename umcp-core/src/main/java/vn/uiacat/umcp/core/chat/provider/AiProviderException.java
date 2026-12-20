package vn.uiacat.umcp.core.chat.provider;

import vn.uiacat.umcp.core.Text;
import vn.uiacat.umcp.core.security.Redactor;

/**
 * A failure talking to an AI provider. The message is safe to show and to log: it is cut to a short length and
 * scrubbed of anything shaped like a credential, and it never contains request headers.
 */
public final class AiProviderException extends Exception {
    private static final long serialVersionUID = 1L;

    public enum Kind {
        /** The provider rejected our API key (HTTP 401/403). */
        AUTH,
        /** Quota or rate limit (HTTP 429). */
        RATE_LIMIT,
        TIMEOUT,
        /** Could not reach the provider (DNS, TLS, connection refused...). */
        NETWORK,
        /** The provider refused the request itself (HTTP 4xx other than the ones above). */
        BAD_REQUEST,
        /** The provider failed (HTTP 5xx, overloaded). */
        SERVER,
        /** The answer did not have the documented shape. */
        PROTOCOL,
        /** The provider's safety system blocked the request or the answer. */
        BLOCKED,
        /** Our own configuration is unusable. */
        CONFIG,
        /** The request was cancelled on our side (player left, shutdown). */
        CANCELLED
    }

    private final Kind kind;
    private final int httpStatus;
    private final long retryAfterSeconds;

    public AiProviderException(Kind kind, String message) {
        this(kind, message, 0, 0, null);
    }

    public AiProviderException(Kind kind, String message, int httpStatus, long retryAfterSeconds, Throwable cause) {
        super(clean(message), cause);
        this.kind = kind;
        this.httpStatus = httpStatus;
        this.retryAfterSeconds = retryAfterSeconds;
    }

    private static String clean(String message) {
        return Redactor.redact(Text.sanitize(message == null ? "" : message, 300));
    }

    public Kind kind() {
        return kind;
    }

    /** The HTTP status that caused this, or 0. */
    public int httpStatus() {
        return httpStatus;
    }

    /** How long the provider asked us to wait, or 0. */
    public long retryAfterSeconds() {
        return retryAfterSeconds;
    }
}
