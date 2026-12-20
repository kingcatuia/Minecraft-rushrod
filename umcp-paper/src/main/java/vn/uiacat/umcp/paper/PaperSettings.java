package vn.uiacat.umcp.paper;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import vn.uiacat.umcp.core.config.ConfigSource;

/**
 * The settings only the Paper adapter needs (limits of the Minecraft tools, the run_command allow-list, the chat
 * listener priority). Everything else lives in the core's {@code UmcpSettings}. Pure Java, so it is unit-tested.
 */
public final class PaperSettings {
    /** Priorities the chat listener may use. MONITOR is excluded: a monitor must not cancel events. */
    public static final List<String> LISTENER_PRIORITIES = List.of("LOWEST", "LOW", "NORMAL", "HIGH", "HIGHEST");

    public final int fillMaxBlocks;
    public final int fillBatchBlocks;
    public final int giveMaxAmount;
    public final int maxListEntries;
    public final int scanMaxRadius;
    public final Set<String> extraDeniedBlocks;
    public final Set<String> extraDeniedItems;
    public final List<String> commandAllowlist;
    public final boolean captureCommandOutput;
    public final String chatListenerPriority;
    public final boolean confirmDestructiveCommands;
    public final boolean debug;

    private PaperSettings(ConfigSource c, List<String> problems) {
        fillMaxBlocks = clamp(c, "tools.limits.fill-max-blocks", 4096, 1, 65_536, problems);
        fillBatchBlocks = clamp(c, "tools.limits.fill-batch-blocks", 512, 16, 4096, problems);
        giveMaxAmount = clamp(c, "tools.limits.give-max-amount", 64, 1, 2304, problems);
        maxListEntries = clamp(c, "tools.limits.max-list-entries", 200, 10, 2000, problems);
        scanMaxRadius = clamp(c, "tools.limits.scan-max-radius", 8, 1, 16, problems);
        extraDeniedBlocks = keys(c.getStringList("tools.denied-blocks"));
        extraDeniedItems = keys(c.getStringList("tools.denied-items"));
        List<String> allowed = new ArrayList<>();
        for (String s : c.getStringList("tools.run-command.allowed")) {
            String t = s.strip().toLowerCase(Locale.ROOT);
            if (t.startsWith("/")) {
                t = t.substring(1);
            }
            if (!t.isEmpty()) {
                allowed.add(t);
            }
        }
        commandAllowlist = List.copyOf(allowed);
        captureCommandOutput = c.getBoolean("tools.run-command.capture-output", false);
        String priority = c.getString("chat.listener-priority", "LOWEST").trim().toUpperCase(Locale.ROOT);
        if (!LISTENER_PRIORITIES.contains(priority)) {
            problems.add("chat.listener-priority must be one of " + String.join(", ", LISTENER_PRIORITIES)
                    + " (using LOWEST)");
            priority = "LOWEST";
        }
        chatListenerPriority = priority;
        confirmDestructiveCommands = c.getBoolean("commands.confirm-destructive", true);
        debug = c.getBoolean("logging.debug", false);
    }

    public static PaperSettings parse(ConfigSource source, List<String> problems) {
        return new PaperSettings(source, problems);
    }

    /** Lower-case, trimmed, without the "minecraft:" prefix, so "Minecraft:TNT" and "tnt" are the same entry. */
    public static Set<String> keys(List<String> raw) {
        Set<String> out = new LinkedHashSet<>();
        for (String s : raw) {
            String t = normalizeKey(s);
            if (!t.isEmpty()) {
                out.add(t);
            }
        }
        return Set.copyOf(out);
    }

    public static String normalizeKey(String s) {
        String t = s == null ? "" : s.strip().toLowerCase(Locale.ROOT);
        return t.startsWith("minecraft:") ? t.substring("minecraft:".length()) : t;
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
