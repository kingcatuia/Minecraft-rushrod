package vn.uiacat.umcp.core.security;

import java.util.regex.Pattern;

/** Scrubs credential-shaped strings from text that is about to be logged or shown publicly. */
public final class Redactor {
    private static final Pattern TOKEN = Pattern.compile("umcp_[A-Za-z0-9_-]{8,}");
    private static final Pattern BEARER = Pattern.compile("(?i)(bearer\\s+)[A-Za-z0-9._~+/=-]{8,}");
    // API keys of AI providers (they must never reach a log either)
    private static final Pattern PROVIDER_KEY = Pattern.compile(
            "\\bsk-(?:ant-|proj-|svcacct-|admin-)?[A-Za-z0-9_-]{12,}|\\bAIza[0-9A-Za-z_-]{16,}");
    private static final Pattern KEY_HEADER = Pattern.compile(
            "(?i)((?:x-api-key|x-goog-api-key|api[_-]?key|authorization)[\"']?\\s*[:=]\\s*[\"']?)[A-Za-z0-9._~+/=-]{8,}");
    private static final Pattern KEY_QUERY = Pattern.compile("(?i)([?&](?:key|api_key|apikey)=)[^&\\s\"']+");

    private Redactor() {
    }

    public static String redact(String text) {
        if (text == null || text.isEmpty()) {
            return text;
        }
        String out = TOKEN.matcher(text).replaceAll("umcp_[REDACTED]");
        out = BEARER.matcher(out).replaceAll("$1[REDACTED]");
        out = PROVIDER_KEY.matcher(out).replaceAll("[REDACTED-KEY]");
        out = KEY_HEADER.matcher(out).replaceAll("$1[REDACTED]");
        out = KEY_QUERY.matcher(out).replaceAll("$1[REDACTED]");
        return out;
    }

    /**
     * Replaces the secret endpoint segment of a request path with a placeholder, e.g.
     * {@code /mcp/AbCd...} becomes {@code /mcp/{endpoint}} (and {@code /mcp/AbCd.../sse} -> {@code /mcp/{endpoint}/sse}).
     */
    public static String maskPath(String path, String basePath, boolean dynamicEndpoint) {
        if (path == null || !dynamicEndpoint || basePath == null || !path.startsWith(basePath + "/")) {
            return path;
        }
        String rest = path.substring(basePath.length() + 1);
        int slash = rest.indexOf('/');
        String tail = slash < 0 ? "" : rest.substring(slash);
        return basePath + "/{endpoint}" + tail;
    }

    /** Shows only a short, non-reversible hint of a secret, e.g. {@code umcp_Ab3d…}. */
    public static String hint(String secret, int visibleAfterPrefix) {
        if (secret == null) {
            return "(none)";
        }
        int prefix = secret.startsWith("umcp_") ? 5 : 0;
        int end = Math.min(secret.length(), prefix + Math.max(0, visibleAfterPrefix));
        return secret.substring(0, end) + "…";
    }
}
