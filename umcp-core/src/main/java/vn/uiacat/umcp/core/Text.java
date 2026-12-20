package vn.uiacat.umcp.core;

import java.util.regex.Pattern;

/** Text helpers for anything that reaches an AI client or an admin's chat from game content. */
public final class Text {
    private static final Pattern LEGACY_COLOR = Pattern.compile("§[0-9a-fk-orA-FK-OR]?");
    private static final Pattern CONTROL = Pattern.compile("[\\p{Cntrl}\\u2028\\u2029&&[^\\n]]");

    private Text() {
    }

    /**
     * Cleans untrusted game text (player names, item names, chat) before it is handed to a model: removes
     * colour codes and control characters and caps the length. This does not make text "safe" against prompt
     * injection - clients must treat tool output as data - but it removes the cheapest tricks.
     */
    public static String sanitize(String text, int maxChars) {
        if (text == null) {
            return "";
        }
        String s = LEGACY_COLOR.matcher(text).replaceAll("");
        s = CONTROL.matcher(s).replaceAll(" ").trim();
        if (s.length() > maxChars) {
            s = cut(s, Math.max(0, maxChars - 1)) + "…";
        }
        return s;
    }

    public static String truncate(String text, int maxChars) {
        if (text == null) {
            return "";
        }
        return text.length() <= maxChars ? text : cut(text, Math.max(0, maxChars - 1)) + "…";
    }

    /**
     * The first {@code n} characters of {@code text}, but never ending in the middle of a surrogate pair: half an
     * emoji is not valid text, and a provider or a strict JSON parser may refuse a request that contains it.
     */
    public static String cut(String text, int n) {
        if (text == null) {
            return "";
        }
        if (n >= text.length()) {
            return text;
        }
        int end = Math.max(0, n);
        if (end > 0 && Character.isHighSurrogate(text.charAt(end - 1)) && Character.isLowSurrogate(text.charAt(end))) {
            end--;
        }
        return text.substring(0, end);
    }
}
