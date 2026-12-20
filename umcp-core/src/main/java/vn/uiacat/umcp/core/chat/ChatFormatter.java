package vn.uiacat.umcp.core.chat;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import vn.uiacat.umcp.core.Text;
import vn.uiacat.umcp.core.security.Redactor;

/**
 * Turns a model's answer into lines fit for Minecraft chat: markdown removed (chat cannot render it), colour
 * codes, control characters and invisible direction marks removed, anything shaped like a credential scrubbed,
 * wrapped to a line length and capped in line count so one answer cannot flood the chat.
 */
public final class ChatFormatter {
    /** An answer ready to print. */
    public record Formatted(List<String> lines, boolean truncated) {
        public Formatted {
            lines = List.copyOf(lines);
        }

        /** The lines joined with newlines (for history and tests). */
        public String joined() {
            return String.join("\n", lines);
        }
    }

    private static final Pattern HEADING = Pattern.compile("^\\s{0,3}#{1,6}\\s+");
    private static final Pattern QUOTE = Pattern.compile("^\\s{0,3}>\\s?");
    private static final Pattern BULLET = Pattern.compile("^(\\s*)[-*+]\\s+");
    private static final Pattern RULE = Pattern.compile("^\\s*([-*_])(\\s*\\1){2,}\\s*$");
    private static final Pattern LINK = Pattern.compile("\\[([^\\]]+)]\\((https?://[^)\\s]+)\\)");
    private static final Pattern BOLD = Pattern.compile("\\*\\*(.+?)\\*\\*");
    // Double underscores only count as emphasis at a word edge: player names such as Dark__Knight__ keep theirs.
    private static final Pattern BOLD2 = Pattern.compile("(?<!\\w)__(?=\\S)(.+?)(?<=\\S)__(?!\\w)");
    private static final Pattern ITALIC = Pattern.compile("(?<![\\w*])\\*(?!\\s)(.+?)(?<!\\s)\\*(?![\\w*])");
    private static final Pattern CODE = Pattern.compile("`([^`]+)`");
    // zero-width characters and text-direction overrides: they can reorder or hide what a line shows
    private static final Pattern INVISIBLE = Pattern.compile(
            "[\\u200B-\\u200F\\u202A-\\u202E\\u2060-\\u2064\\u2066-\\u2069\\uFEFF]");
    private static final int MAX_CHARS = 8000;
    private static final int MIN_WIDTH = 2;

    private ChatFormatter() {
    }

    /**
     * Plain text of an answer: no markdown, no colour codes, no secrets. {@code secrets} are literal strings (such as
     * the current endpoint id) that must never be shown, whatever they look like.
     */
    public static String plain(String raw, List<String> secrets) {
        String s = raw == null ? "" : raw.replace("\r\n", "\n").replace('\r', '\n');
        s = Text.sanitize(s, MAX_CHARS * 2);
        s = INVISIBLE.matcher(s).replaceAll("");
        // Hide secrets BEFORE markdown handling: stripping emphasis marks could otherwise alter a secret that
        // contains underscores or asterisks so that the literal match no longer finds it.
        s = scrub(s, secrets);
        StringBuilder out = new StringBuilder();
        boolean fenced = false;
        for (String line : s.split("\n", -1)) {
            String t = line;
            if (t.stripLeading().startsWith("```")) {
                fenced = !fenced;
                continue;
            }
            if (!fenced) {
                if (RULE.matcher(t).matches()) {
                    continue;
                }
                t = HEADING.matcher(t).replaceFirst("");
                t = QUOTE.matcher(t).replaceFirst("");
                t = BULLET.matcher(t).replaceFirst("$1• ");
                t = LINK.matcher(t).replaceAll("$1 ($2)");
                t = BOLD.matcher(t).replaceAll("$1");
                t = BOLD2.matcher(t).replaceAll("$1");
                t = ITALIC.matcher(t).replaceAll("$1");
                t = CODE.matcher(t).replaceAll("$1");
            }
            out.append(t).append('\n');
        }
        // ...and again afterwards: removing markup can join pieces into something credential-shaped
        return scrub(out.toString().strip(), secrets);
    }

    /** Removes credential-shaped text and the given literal secrets. Applied to everything that leaves the plugin. */
    public static String scrub(String text, List<String> secrets) {
        String s = Redactor.redact(text);
        if (s != null && secrets != null) {
            for (String secret : secrets) {
                if (secret != null && secret.length() >= 8) {
                    s = s.replace(secret, "[hidden]");
                }
            }
        }
        return s;
    }

    public static Formatted format(String raw, int maxLineChars, int maxLines, List<String> secrets) {
        List<String> lines = wrap(plain(raw, secrets), maxLineChars);
        int cap = Math.max(0, maxLines);
        boolean truncated = lines.size() > cap;
        if (truncated) {
            lines = new ArrayList<>(lines.subList(0, cap));
            while (!lines.isEmpty() && lines.get(lines.size() - 1).isEmpty()) {
                lines.remove(lines.size() - 1); // do not end on the blank separator the cut left behind
            }
        }
        return new Formatted(lines, truncated);
    }

    static List<String> wrap(String text, int maxChars) {
        int max = Math.max(MIN_WIDTH, maxChars);
        List<String> lines = new ArrayList<>();
        boolean lastBlank = true;
        for (String para : text.split("\n", -1)) {
            String p = para.strip();
            if (p.isEmpty()) {
                if (!lastBlank) {
                    lines.add("");
                    lastBlank = true;
                }
                continue;
            }
            lastBlank = false;
            StringBuilder cur = new StringBuilder();
            for (String word : p.split("\\s+")) {
                String w = word;
                while (w.length() > max) {
                    if (cur.length() > 0) {
                        lines.add(cur.toString());
                        cur.setLength(0);
                    }
                    int cut = max;
                    if (Character.isLowSurrogate(w.charAt(cut))) {
                        cut--; // never split a surrogate pair (max >= 2, so at least one character is taken)
                    }
                    lines.add(w.substring(0, cut));
                    w = w.substring(cut);
                }
                if (cur.length() == 0) {
                    cur.append(w);
                } else if (cur.length() + 1 + w.length() <= max) {
                    cur.append(' ').append(w);
                } else {
                    lines.add(cur.toString());
                    cur.setLength(0);
                    cur.append(w);
                }
            }
            if (cur.length() > 0) {
                lines.add(cur.toString());
            }
        }
        while (!lines.isEmpty() && lines.get(lines.size() - 1).isEmpty()) {
            lines.remove(lines.size() - 1);
        }
        return lines;
    }
}
