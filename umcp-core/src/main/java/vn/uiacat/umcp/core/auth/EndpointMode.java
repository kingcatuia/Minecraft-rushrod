package vn.uiacat.umcp.core.auth;

import java.util.Locale;

/** Whether the endpoint URL is a constant ({@code /mcp}) or a random per-credential path ({@code /mcp/<id>}). */
public enum EndpointMode {
    FIXED("fixed"),
    DYNAMIC("dynamic");

    private final String id;

    EndpointMode(String id) {
        this.id = id;
    }

    public String id() {
        return id;
    }

    public static EndpointMode parse(String text, EndpointMode fallback) {
        if (text == null) {
            return fallback;
        }
        String t = text.trim().toLowerCase(Locale.ROOT);
        for (EndpointMode m : values()) {
            if (m.id.equals(t)) {
                return m;
            }
        }
        return fallback;
    }
}
