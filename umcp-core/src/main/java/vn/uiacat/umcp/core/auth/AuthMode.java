package vn.uiacat.umcp.core.auth;

import java.util.Locale;

/** How a client proves it may use the endpoint. */
public enum AuthMode {
    /** {@code Authorization: Bearer <token>} is required. Works with every client that can send a header. */
    BEARER("bearer"),
    /**
     * The (dynamic) endpoint URL itself is the secret; no header is needed. For clients whose UI cannot send a
     * custom header (for example a connector form with only "No authentication"). Weaker: URLs end up in proxy logs.
     */
    ENDPOINT_SECRET("endpoint-secret"),
    /** Both the secret endpoint URL and the bearer token are required. */
    BOTH("both");

    private final String id;

    AuthMode(String id) {
        this.id = id;
    }

    public String id() {
        return id;
    }

    public boolean needsToken() {
        return this != ENDPOINT_SECRET;
    }

    public boolean needsSecretEndpoint() {
        return this != BEARER;
    }

    public static AuthMode parse(String text, AuthMode fallback) {
        if (text == null) {
            return fallback;
        }
        String t = text.trim().toLowerCase(Locale.ROOT).replace('_', '-');
        for (AuthMode m : values()) {
            if (m.id.equals(t)) {
                return m;
            }
        }
        return fallback;
    }
}
