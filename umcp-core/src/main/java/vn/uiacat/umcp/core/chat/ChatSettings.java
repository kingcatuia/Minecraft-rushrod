package vn.uiacat.umcp.core.chat;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import vn.uiacat.umcp.core.config.ConfigSource;

/** Settings of the in-game AI chat ({@code @ai ...} in Minecraft chat). */
public final class ChatSettings {
    /** AI chat can never run console commands, whatever the config says. */
    public static final String NEVER_FROM_CHAT = "console";

    public final boolean enabled;
    public final String prefix;
    public final boolean publicReplies;
    public final boolean echoPrompt;
    public final String providerId;
    public final Set<String> allowedGroups;
    public final String systemPromptExtra;

    public final int cooldownSeconds;
    public final int requestsPerMinute;
    public final int maxConcurrentRequests;
    public final int maxPromptChars;
    public final int maxSteps;
    public final int maxOutputTokens;
    public final int requestTimeoutSeconds;
    public final int totalTimeoutSeconds;
    public final int maxToolResultChars;

    public final int historyMaxTurns;
    public final int historyMaxChars;
    public final int historyIdleMinutes;
    public final boolean clearHistoryOnQuit;

    public final boolean showProgress;
    public final int maxLineChars;
    public final int maxLines;

    public final Map<String, ProviderSettings> providers;

    private ChatSettings(ConfigSource c, Function<String, String> env, List<String> problems, List<String> warnings) {
        enabled = c.getBoolean("chat.enabled", false);
        String p = c.getString("chat.prefix", "@ai").trim();
        if (p.isEmpty() || p.chars().anyMatch(Character::isWhitespace)) {
            problems.add("chat.prefix must be a non-empty word without spaces");
            p = "@ai";
        }
        prefix = p;
        String replyMode = c.getString("chat.reply-mode", "private").trim();
        publicReplies = "public".equalsIgnoreCase(replyMode);
        if (!publicReplies && !"private".equalsIgnoreCase(replyMode)) {
            warnings.add("chat.reply-mode must be 'private' or 'public' (using private)");
        }
        echoPrompt = c.getBoolean("chat.echo-prompt", true);
        providerId = c.getString("chat.provider", "").trim();
        Set<String> groups = new LinkedHashSet<>();
        List<String> configured = c.contains("chat.allowed-groups") ? c.getStringList("chat.allowed-groups")
                : List.of("read", "chat", "player", "world");
        for (String g : configured) {
            String id = g.trim().toLowerCase(Locale.ROOT);
            if (id.isEmpty()) {
                continue;
            }
            if (id.equals(NEVER_FROM_CHAT)) {
                warnings.add("chat.allowed-groups: the 'console' group is never available from AI chat; ignored");
                continue;
            }
            groups.add(id);
        }
        allowedGroups = Set.copyOf(groups);
        systemPromptExtra = c.getString("chat.system-prompt-extra", "").trim();

        cooldownSeconds = clamp(c, "chat.limits.cooldown-seconds", 3, 0, 3600, problems);
        requestsPerMinute = clamp(c, "chat.limits.requests-per-minute", 6, 0, 600, problems);
        maxConcurrentRequests = clamp(c, "chat.limits.max-concurrent-requests", 4, 1, 64, problems);
        maxPromptChars = clamp(c, "chat.limits.max-prompt-chars", 500, 20, 4000, problems);
        maxSteps = clamp(c, "chat.limits.max-steps", 8, 1, 32, problems);
        maxOutputTokens = clamp(c, "chat.limits.max-output-tokens", 1024, 64, 16384, problems);
        requestTimeoutSeconds = clamp(c, "chat.limits.request-timeout-seconds", 60, 5, 600, problems);
        totalTimeoutSeconds = clamp(c, "chat.limits.total-timeout-seconds", 120, 10, 1800, problems);
        maxToolResultChars = clamp(c, "chat.limits.max-tool-result-chars", 6000, 200, 100_000, problems);

        historyMaxTurns = clamp(c, "chat.history.max-turns", 8, 0, 50, problems);
        historyMaxChars = clamp(c, "chat.history.max-chars", 8000, 500, 100_000, problems);
        historyIdleMinutes = clamp(c, "chat.history.idle-minutes", 30, 1, 10_080, problems);
        clearHistoryOnQuit = c.getBoolean("chat.history.clear-on-quit", true);

        showProgress = c.getBoolean("chat.display.show-progress", true);
        maxLineChars = clamp(c, "chat.display.max-line-chars", 240, 40, 1000, problems);
        maxLines = clamp(c, "chat.display.max-lines", 10, 1, 50, problems);

        Map<String, ProviderSettings> map = new LinkedHashMap<>();
        for (String id : c.getKeys("chat.providers")) {
            String base = "chat.providers." + id + ".";
            String type = c.getString(base + "type", id).trim().toLowerCase(Locale.ROOT);
            String baseUrl = c.getString(base + "base-url", defaultBaseUrl(type));
            if (baseUrl.isBlank()) {
                baseUrl = defaultBaseUrl(type);
            }
            String model = c.getString(base + "model", "");
            String envName = c.getString(base + "api-key-env", "").trim();
            // Read even when the variable supplies the key: a setting nobody asks for is reported as a typo.
            String inline = c.getString(base + "api-key", "").trim();
            String key = "";
            String source = "none";
            if (!envName.isEmpty()) {
                String v = env.apply(envName);
                if (v != null && !v.isBlank()) {
                    key = v;
                    source = "env:" + envName;
                }
            }
            if (key.isEmpty() && !inline.isEmpty()) {
                key = inline;
                source = "config";
                warnings.add("chat.providers." + id + ".api-key is stored in plain text in config.yml; "
                        + "prefer api-key-env with an environment variable");
            }
            map.put(id, new ProviderSettings(id, type, baseUrl, model, key, source));
        }
        providers = Collections.unmodifiableMap(map); // keeps the order of the config file (Map.copyOf would not)
    }

    public static ChatSettings parse(ConfigSource c, Function<String, String> env, List<String> problems,
                                     List<String> warnings) {
        return new ChatSettings(c, env, problems, warnings);
    }

    public static String defaultBaseUrl(String type) {
        switch (type == null ? "" : type) {
            case "anthropic":
                return "https://api.anthropic.com";
            case "openai":
                return "https://api.openai.com/v1";
            case "gemini":
                return "https://generativelanguage.googleapis.com/v1beta";
            default:
                return "";
        }
    }

    /** May AI chat use tools of this group at all (before per-player permissions are applied)? */
    public boolean groupAllowed(String group) {
        return !NEVER_FROM_CHAT.equals(group) && allowedGroups.contains(group);
    }

    public ProviderSettings activeProvider() {
        return providers.get(providerId);
    }

    /**
     * Returns the prompt if {@code message} starts with the trigger prefix (case-insensitive, followed by a space,
     * comma, colon or the end of the message), otherwise {@code null}. {@code "@airplane"} is not a trigger.
     */
    public String extractPrompt(String message) {
        if (message == null) {
            return null;
        }
        String m = message.stripLeading();
        if (m.length() < prefix.length() || !m.regionMatches(true, 0, prefix, 0, prefix.length())) {
            return null;
        }
        if (m.length() == prefix.length()) {
            return "";
        }
        char next = m.charAt(prefix.length());
        if (!(Character.isWhitespace(next) || next == ',' || next == ':')) {
            return null;
        }
        return m.substring(prefix.length() + 1).strip();
    }

    public List<String> providerIds() {
        return new ArrayList<>(providers.keySet());
    }

    private static int clamp(ConfigSource c, String path, int def, int min, int max, List<String> problems) {
        int v = c.getInt(path, def);
        if (v < min || v > max) {
            problems.add(path + " must be between " + min + " and " + max + " (using " + def + ")");
            return def;
        }
        return v;
    }
}
