package vn.uiacat.umcp.core.config;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Pattern;
import vn.uiacat.umcp.core.auth.AuthMode;
import vn.uiacat.umcp.core.auth.EndpointMode;
import vn.uiacat.umcp.core.chat.ChatSettings;
import vn.uiacat.umcp.core.mcp.ToolPolicy;
import vn.uiacat.umcp.core.transport.Cidr;

/**
 * Immutable, validated settings of the connector. Parsing never throws: invalid values fall back to safe defaults
 * and are reported in {@link #problems()}; {@link #fatalProblems()} lists those that must stop the gateway from
 * starting (for example an unsafe bind address).
 */
public final class UmcpSettings {
    private static final Pattern BASE_PATH = Pattern.compile("/[A-Za-z0-9_-]+(/[A-Za-z0-9_-]+)*");

    // server
    public final String language;
    public final String host;
    public final int port;
    public final String basePath;
    public final String publicUrl;
    public final boolean allowInsecurePublicBind;
    public final int httpThreads;
    public final boolean tlsEnabled;
    public final String tlsKeystore;
    private final String tlsKeystorePassword;
    public final List<String> trustedProxies;

    // auth
    public final AuthMode authMode;
    public final EndpointMode endpointMode;
    public final int revealWindowSeconds;
    public final boolean allowExportFile;

    // security
    public final List<String> allowedOrigins;
    public final int maxBodyBytes;
    public final int maxFailures;
    public final int failureWindowSeconds;
    public final int lockoutSeconds;
    public final int perIpPerMinute;
    public final int perIpBurst;
    public final int confirmationTtlSeconds;
    public final int maxPendingApprovals;

    // transport
    public final boolean legacySse;
    public final int sessionIdleMinutes;
    public final int maxSessions;

    // tools
    public final int toolTimeoutMs;
    public final int maxConcurrentTools;
    public final int toolCallsPerMinute;
    public final ToolPolicy toolPolicy;

    // audit
    public final boolean auditEnabled;
    public final int auditMaxKb;
    public final int auditKeepFiles;

    // AI chat
    public final ChatSettings chat;

    private final List<String> problems = new ArrayList<>();
    private final List<String> fatal = new ArrayList<>();
    private final List<String> warnings = new ArrayList<>();

    private UmcpSettings(ConfigSource c, Function<String, String> env) {
        language = c.getString("language", "vi").trim().equalsIgnoreCase("en") ? "en" : "vi";

        host = c.getString("server.host", "127.0.0.1").trim();
        port = ranged(c, "server.port", 8765, 1, 65535);
        String bp = c.getString("server.base-path", "/mcp").trim();
        while (bp.length() > 1 && bp.endsWith("/")) {
            bp = bp.substring(0, bp.length() - 1);
        }
        if (!BASE_PATH.matcher(bp).matches()) {
            fatal.add("server.base-path must look like /mcp (letters, digits, '-' and '_' only)");
            bp = "/mcp";
        }
        basePath = bp;
        String pub = c.getString("server.public-url", "").trim();
        while (pub.endsWith("/")) {
            pub = pub.substring(0, pub.length() - 1);
        }
        publicUrl = pub;
        allowInsecurePublicBind = c.getBoolean("server.allow-insecure-public-bind", false);
        httpThreads = ranged(c, "server.threads", 8, 2, 128);
        tlsEnabled = c.getBoolean("server.tls.enabled", false);
        tlsKeystore = c.getString("server.tls.keystore", "tls/keystore.p12").trim();
        String envPassword = env.apply("UMCP_KEYSTORE_PASSWORD");
        tlsKeystorePassword = envPassword != null && !envPassword.isEmpty() ? envPassword
                : c.getString("server.tls.keystore-password", "");
        // A reverse proxy or tunnel on the same machine connects from loopback; trusting its X-Forwarded-For lets
        // lockouts and rate limits apply to the real client instead of to everyone at once.
        trustedProxies = c.contains("server.trusted-proxies") ? List.copyOf(c.getStringList("server.trusted-proxies"))
                : List.of("127.0.0.1", "::1");

        authMode = AuthMode.parse(c.getString("auth.mode", "bearer"), null) != null
                ? AuthMode.parse(c.getString("auth.mode", "bearer"), AuthMode.BEARER)
                : fallbackAuth(c);
        endpointMode = EndpointMode.parse(c.getString("auth.endpoint-mode", "dynamic"), null) != null
                ? EndpointMode.parse(c.getString("auth.endpoint-mode", "dynamic"), EndpointMode.DYNAMIC)
                : fallbackEndpoint(c);
        revealWindowSeconds = ranged(c, "auth.reveal-window-seconds", 900, 30, 86_400);
        allowExportFile = c.getBoolean("auth.allow-export-file", true);
        if (authMode.needsSecretEndpoint() && endpointMode != EndpointMode.DYNAMIC) {
            fatal.add("auth.mode '" + authMode.id() + "' needs auth.endpoint-mode: dynamic "
                    + "(the secret is the random endpoint URL)");
        }

        allowedOrigins = List.copyOf(c.getStringList("security.allowed-origins"));
        maxBodyBytes = ranged(c, "security.max-body-bytes", 1_048_576, 1024, 16_777_216);
        maxFailures = ranged(c, "security.failed-auth.max-failures", 10, 0, 1000);
        failureWindowSeconds = ranged(c, "security.failed-auth.window-seconds", 300, 10, 86_400);
        lockoutSeconds = ranged(c, "security.failed-auth.lockout-seconds", 300, 10, 604_800);
        perIpPerMinute = ranged(c, "security.rate-limit.per-ip-per-minute", 600, 0, 100_000);
        perIpBurst = ranged(c, "security.rate-limit.per-ip-burst", 120, 1, 100_000);
        confirmationTtlSeconds = ranged(c, "security.confirmation.ttl-seconds", 180, 15, 3600);
        maxPendingApprovals = ranged(c, "security.confirmation.max-pending", 10, 1, 200);

        legacySse = c.getBoolean("transport.legacy-sse", true);
        sessionIdleMinutes = ranged(c, "transport.session-idle-minutes", 30, 1, 1440);
        maxSessions = ranged(c, "transport.max-sessions", 64, 1, 1000);

        toolTimeoutMs = ranged(c, "tools.timeout-ms", 8000, 500, 120_000);
        maxConcurrentTools = ranged(c, "tools.max-concurrent", 6, 1, 64);
        toolCallsPerMinute = ranged(c, "tools.calls-per-minute", 120, 0, 100_000);
        Map<String, ToolPolicy.Group> groups = new LinkedHashMap<>();
        Set<String> ids = new LinkedHashSet<>(ToolPolicy.BUILTIN_GROUPS);
        ids.addAll(c.getKeys("tools.groups"));
        for (String id : ids) {
            boolean isRead = id.equals("read");
            groups.put(id, new ToolPolicy.Group(c.getBoolean("tools.groups." + id + ".enabled", isRead),
                    c.getBoolean("tools.groups." + id + ".require-confirmation", !isRead)));
        }
        toolPolicy = new ToolPolicy(groups);

        auditEnabled = c.getBoolean("audit.enabled", true);
        auditMaxKb = ranged(c, "audit.max-size-kb", 5120, 64, 1_048_576);
        auditKeepFiles = ranged(c, "audit.keep-files", 3, 1, 50);

        chat = ChatSettings.parse(c, env, problems, warnings);

        for (String proxy : trustedProxies) {
            try {
                Cidr.parse(proxy);
            } catch (IllegalArgumentException e) {
                fatal.add("server.trusted-proxies: " + e.getMessage());
            }
        }
        if (!publicUrl.isEmpty() && (publicUrl.endsWith(basePath) || publicUrl.contains("/mcp/"))) {
            warnings.add("server.public-url should be the address without the endpoint path (no '" + basePath
                    + "' at the end); the connector adds the path itself.");
        }

        // safety rules that depend on several values
        boolean loopback = isLoopback(host);
        if (!loopback && !tlsEnabled && !allowInsecurePublicBind) {
            fatal.add("server.host '" + host + "' is reachable from other machines but TLS is off, so the access "
                    + "token would travel in clear text. Bind to 127.0.0.1 and put an HTTPS reverse proxy / tunnel in "
                    + "front, enable server.tls, or set server.allow-insecure-public-bind: true if you accept the risk.");
        }
        if (!loopback && !tlsEnabled && allowInsecurePublicBind) {
            warnings.add("Plain HTTP on a public address: tokens and tool results are not encrypted.");
        }
        if (publicUrl.startsWith("http://") && !isLoopbackUrl(publicUrl)) {
            warnings.add("server.public-url uses http://. ChatGPT, Claude and Gemini connectors require HTTPS.");
        }
        if (authMode != AuthMode.BEARER && !publicUrl.startsWith("https://")) {
            warnings.add("auth.mode '" + authMode.id() + "' puts the secret in the URL: only use it over HTTPS.");
        }
    }

    public static UmcpSettings parse(ConfigSource source, Function<String, String> env) {
        return new UmcpSettings(source, env);
    }

    public static UmcpSettings parse(ConfigSource source) {
        return new UmcpSettings(source, System::getenv);
    }

    /** Values that are wrong but have a safe fallback. */
    public List<String> problems() {
        return List.copyOf(problems);
    }

    /** Problems that must stop the gateway from starting. */
    public List<String> fatalProblems() {
        return List.copyOf(fatal);
    }

    public List<String> warnings() {
        return List.copyOf(warnings);
    }

    public String tlsKeystorePassword() {
        return tlsKeystorePassword;
    }

    public static boolean isLoopback(String host) {
        String h = host == null ? "" : host.toLowerCase(Locale.ROOT);
        return h.equals("127.0.0.1") || h.equals("localhost") || h.equals("::1") || h.equals("[::1]")
                || h.startsWith("127.");
    }

    private static boolean isLoopbackUrl(String url) {
        String u = url.toLowerCase(Locale.ROOT);
        return u.startsWith("http://localhost") || u.startsWith("http://127.") || u.startsWith("http://[::1]");
    }

    private AuthMode fallbackAuth(ConfigSource c) {
        problems.add("auth.mode '" + c.getString("auth.mode", "") + "' is not one of bearer, endpoint-secret, both "
                + "(using bearer)");
        return AuthMode.BEARER;
    }

    private EndpointMode fallbackEndpoint(ConfigSource c) {
        problems.add("auth.endpoint-mode '" + c.getString("auth.endpoint-mode", "")
                + "' is not fixed or dynamic (using dynamic)");
        return EndpointMode.DYNAMIC;
    }

    private int ranged(ConfigSource c, String path, int def, int min, int max) {
        int v = c.getInt(path, def);
        if (v < min || v > max) {
            problems.add(path + " must be between " + min + " and " + max + " (using " + def + ")");
            return def;
        }
        return v;
    }
}
