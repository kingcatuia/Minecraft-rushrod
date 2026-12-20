package vn.uiacat.umcp.core.auth;

import java.util.Locale;

/** What a regenerate/revoke operation applies to. */
public enum RotateScope {
    TOKEN,
    ENDPOINT,
    ALL;

    public static RotateScope parse(String text, RotateScope fallback) {
        if (text == null || text.isBlank()) {
            return fallback;
        }
        try {
            return RotateScope.valueOf(text.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
