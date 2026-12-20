package vn.uiacat.umcp.paper;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Small text helpers for what the plugin prints. No Minecraft types, so they are unit-tested. */
final class Fmt {
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final Pattern LINE_COLUMN = Pattern.compile("line (\\d+), column (\\d+)");

    private Fmt() {
    }

    /** "45s", "5m 12s", "2h 3m", "1d 4h". Negative durations count as zero. */
    static String duration(Duration d) {
        long s = d == null ? 0 : Math.max(0, d.getSeconds());
        if (s < 60) {
            return s + "s";
        }
        long m = s / 60;
        if (m < 60) {
            return m + "m " + (s % 60) + "s";
        }
        long h = m / 60;
        if (h < 24) {
            return h + "h " + (m % 60) + "m";
        }
        return (h / 24) + "d " + (h % 24) + "h";
    }

    /** The time in the server's own zone, or "-" when there is none. */
    static String time(Instant t) {
        return time(t, ZoneId.systemDefault());
    }

    static String time(Instant t, ZoneId zone) {
        return t == null ? "-" : TIME.format(t.atZone(zone));
    }

    /** The first characters of a long id, enough to tell two apart. */
    static String shortId(String id) {
        if (id == null) {
            return "-";
        }
        return id.length() <= 8 ? id : id.substring(0, 8) + "…";
    }

    /**
     * What is wrong with a config file that did not load, WITHOUT quoting the file: a YAML parser's message repeats the
     * offending line of the file, and that line may hold an API key. Only the position is reported.
     */
    static String yamlProblem(Throwable error, String language) {
        Throwable t = error;
        for (int depth = 0; t != null && depth < 8; depth++, t = t.getCause()) {
            String message = t.getMessage();
            if (message != null) {
                Matcher m = LINE_COLUMN.matcher(message);
                if (m.find()) {
                    return Msg.YAML_AT_LINE.text(language, m.group(1), m.group(2));
                }
            }
        }
        return Msg.YAML_UNREADABLE.text(language, error == null ? "?" : error.getClass().getSimpleName());
    }
}
