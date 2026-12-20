package vn.uiacat.umcp.paper.tools;

import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;
import vn.uiacat.umcp.core.Text;
import vn.uiacat.umcp.core.json.Json;
import vn.uiacat.umcp.core.mcp.ToolException;
import vn.uiacat.umcp.core.security.Redactor;

/**
 * Parsing and validation of tool arguments, free of any Minecraft type. The tool schemas already check types and
 * ranges before a handler runs; these helpers repeat the checks that matter (a handler must not trust that) and turn
 * a failure into a {@link ToolException} whose message is meant for the model.
 */
public final class Args {
    /** Minecraft's horizontal world limit; a block coordinate beyond it is certainly a mistake. */
    static final int MAX_COORD = 30_000_000;

    enum Weather { CLEAR, RAIN, THUNDER }

    // legacy colour codes: the section sign (U+00A7) plus the code letter that follows it, if there is one
    private static final Pattern COLOR_CODE = Pattern.compile("\\u00A7[0-9A-Fa-fK-Ok-oRrXx]?");
    private static final Pattern BLOCK_ID = Pattern.compile("[A-Za-z0-9_:\\[\\]=,.\\-]{1,256}");
    private static final Pattern DIGITS = Pattern.compile("[0-9]{1,6}");
    // zero-width characters and text-direction overrides: they can hide or reorder what a message shows
    private static final Pattern INVISIBLE = Pattern.compile(
            "[\\u200B-\\u200F\\u202A-\\u202E\\u2060-\\u2064\\u2066-\\u2069\\uFEFF]");

    private Args() {
    }

    /** A required, non-blank string of at most {@code maxLen} characters. */
    static String string(Map<String, Object> args, String name, int maxLen) throws ToolException {
        String s = optString(args, name, maxLen);
        if (s == null) {
            throw new ToolException("'" + name + "' is required.");
        }
        return s;
    }

    /** An optional string; {@code null} when absent or blank. */
    static String optString(Map<String, Object> args, String name, int maxLen) throws ToolException {
        Object v = args.get(name);
        if (v == null) {
            return null;
        }
        if (!(v instanceof String)) {
            throw new ToolException("'" + name + "' must be a string.");
        }
        String s = ((String) v).strip();
        if (s.isEmpty()) {
            return null;
        }
        if (s.length() > maxLen) {
            throw new ToolException("'" + name + "' is longer than " + maxLen + " characters.");
        }
        return s;
    }

    /** A required integer block coordinate within the world's horizontal limit. */
    static int blockCoord(Map<String, Object> args, String name) throws ToolException {
        Long v = Json.asLong(args.get(name));
        if (v == null) {
            throw new ToolException("'" + name + "' must be an integer.");
        }
        if (v < -MAX_COORD || v > MAX_COORD) {
            throw new ToolException("'" + name + "' is outside the world (" + MAX_COORD + " blocks from the origin).");
        }
        return (int) (long) v;
    }

    /** A required finite number within the world's horizontal limit. */
    static double coord(Map<String, Object> args, String name) throws ToolException {
        Double v = Json.asDouble(args.get(name));
        if (v == null || v.isNaN() || v.isInfinite()) {
            throw new ToolException("'" + name + "' must be a number.");
        }
        if (v < -MAX_COORD || v > MAX_COORD) {
            throw new ToolException("'" + name + "' is outside the world (" + MAX_COORD + " blocks from the origin).");
        }
        return v;
    }

    /** An optional integer in {@code [min, max]}; {@code def} when absent. */
    static int intInRange(Map<String, Object> args, String name, int def, int min, int max) throws ToolException {
        Object raw = args.get(name);
        if (raw == null) {
            return def;
        }
        Long v = Json.asLong(raw);
        if (v == null || v < min || v > max) {
            throw new ToolException("'" + name + "' must be an integer between " + min + " and " + max + ".");
        }
        return (int) (long) v;
    }

    static boolean flag(Map<String, Object> args, String name, boolean def) throws ToolException {
        Object raw = args.get(name);
        if (raw == null) {
            return def;
        }
        if (!(raw instanceof Boolean)) {
            throw new ToolException("'" + name + "' must be true or false.");
        }
        return (Boolean) raw;
    }

    /**
     * Text an AI wants to show to players: no legacy colour codes, no control or invisible characters, one line,
     * nothing shaped like a credential, at most {@code maxChars} characters.
     */
    public static String cleanText(String raw, int maxChars) {
        if (raw == null) {
            return "";
        }
        String s = COLOR_CODE.matcher(INVISIBLE.matcher(raw).replaceAll("")).replaceAll("");
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            sb.append(Character.isISOControl(c) ? ' ' : c);
        }
        String line = sb.toString().replaceAll("\\s+", " ").strip();
        return Text.cut(Redactor.redact(line), maxChars).strip();
    }

    /** A material name or a full block-data string such as {@code minecraft:oak_stairs[facing=north]}. */
    static String blockId(String raw) throws ToolException {
        String s = raw == null ? "" : raw.strip();
        if (s.isEmpty()) {
            throw new ToolException("The block name is empty.");
        }
        if (!BLOCK_ID.matcher(s).matches()) {
            throw new ToolException("The block name has characters a block name cannot have.");
        }
        if (s.toLowerCase(Locale.ROOT).contains("legacy")) {
            throw new ToolException("Legacy block names are not supported; use a current name such as oak_planks.");
        }
        return s;
    }

    /** Time of day in ticks: a name (day, noon, sunset, night, midnight, sunrise) or a number from 0 to 23999. */
    static long parseTime(String raw) throws ToolException {
        String s = raw == null ? "" : raw.strip().toLowerCase(Locale.ROOT);
        switch (s) {
            case "day":
                return 1000;
            case "noon":
                return 6000;
            case "sunset":
                return 12000;
            case "night":
                return 13000;
            case "midnight":
                return 18000;
            case "sunrise":
                return 23000;
            default:
                break;
        }
        if (DIGITS.matcher(s).matches()) {
            long v = Long.parseLong(s);
            if (v <= 23999) {
                return v;
            }
        }
        throw new ToolException("'time' must be day, noon, sunset, night, midnight, sunrise or a number from 0 to 23999.");
    }

    static Weather parseWeather(String raw) throws ToolException {
        String s = raw == null ? "" : raw.strip().toLowerCase(Locale.ROOT);
        switch (s) {
            case "clear":
            case "sun":
            case "sunny":
                return Weather.CLEAR;
            case "rain":
            case "rainy":
            case "storm":
                return Weather.RAIN;
            case "thunder":
            case "thunderstorm":
                return Weather.THUNDER;
            default:
                throw new ToolException("'weather' must be clear, rain or thunder.");
        }
    }

    /** The upper-case game mode name Bukkit's GameMode enum uses; accepts 0-3 and common short forms. */
    static String parseGameMode(String raw) throws ToolException {
        String s = raw == null ? "" : raw.strip().toLowerCase(Locale.ROOT);
        switch (s) {
            case "survival":
            case "s":
            case "0":
                return "SURVIVAL";
            case "creative":
            case "c":
            case "1":
                return "CREATIVE";
            case "adventure":
            case "a":
            case "2":
                return "ADVENTURE";
            case "spectator":
            case "sp":
            case "3":
                return "SPECTATOR";
            default:
                throw new ToolException("'mode' must be survival, creative, adventure or spectator.");
        }
    }
}
