package vn.uiacat.umcp.paper;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A deliberately small and strict reader for the YAML subset that config.yml uses: nested maps, "- item" lists,
 * [a, b] lists, quoted and plain scalars, comments. Anything else is rejected, so the shipped file cannot quietly
 * grow constructs that this reader (and therefore the tests) does not understand, and every value it accepts means
 * the same in a full YAML 1.1 parser such as the one Bukkit uses. Test code only: the plugin reads YAML through Bukkit.
 */
final class MiniYaml {
    static final class YamlError extends RuntimeException {
        private static final long serialVersionUID = 1L;

        YamlError(int line, String message) {
            super("line " + line + ": " + message);
        }
    }

    private record Line(int no, int indent, String text) {
    }

    private static final Pattern KEY = Pattern.compile("^([A-Za-z0-9_-]+):(?: +(.*))?$");
    private static final Pattern INTEGER = Pattern.compile("-?[0-9]+");
    /** Words YAML 1.1 turns into booleans or null; writing them unquoted is a trap, so they are refused. */
    private static final Set<String> AMBIGUOUS = Set.of("yes", "no", "on", "off", "y", "n", "null", "~");

    private final List<Line> lines = new ArrayList<>();
    private int pos;

    private MiniYaml() {
    }

    static Map<String, Object> parse(String text) {
        MiniYaml y = new MiniYaml();
        y.read(text);
        if (y.lines.isEmpty()) {
            return new LinkedHashMap<>();
        }
        Line first = y.lines.get(0);
        if (first.indent() != 0) {
            throw new YamlError(first.no(), "the document must start at column 0");
        }
        Object root = y.block(0);
        if (!(root instanceof Map)) {
            throw new YamlError(first.no(), "the document must be a map");
        }
        if (y.pos < y.lines.size()) {
            throw new YamlError(y.lines.get(y.pos).no(), "unexpected content");
        }
        @SuppressWarnings("unchecked")
        Map<String, Object> map = (Map<String, Object>) root;
        return map;
    }

    // ------------------------------------------------------------------------------------------------ lines

    private void read(String text) {
        String[] raw = text.split("\n", -1);
        for (int i = 0; i < raw.length; i++) {
            String line = raw[i];
            if (line.endsWith("\r")) {
                line = line.substring(0, line.length() - 1);
            }
            if (line.indexOf('\t') >= 0) {
                throw new YamlError(i + 1, "tab character (YAML forbids tabs in indentation)");
            }
            String content = stripComment(line, i + 1).stripTrailing();
            if (content.isBlank()) {
                continue;
            }
            int indent = 0;
            while (indent < content.length() && content.charAt(indent) == ' ') {
                indent++;
            }
            lines.add(new Line(i + 1, indent, content.substring(indent)));
        }
    }

    /** Cuts the comment, ignoring a # inside quotes; a # only starts a comment at the start or after a space. */
    private static String stripComment(String line, int no) {
        boolean dq = false;
        boolean sq = false;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (dq) {
                if (c == '\\') {
                    i++;
                } else if (c == '"') {
                    dq = false;
                }
            } else if (sq) {
                if (c == '\'') {
                    sq = false;
                }
            } else if (c == '"') {
                dq = true;
            } else if (c == '\'') {
                sq = true;
            } else if (c == '#' && (i == 0 || line.charAt(i - 1) == ' ')) {
                return line.substring(0, i);
            }
        }
        if (dq || sq) {
            throw new YamlError(no, "unterminated quote");
        }
        return line;
    }

    // ------------------------------------------------------------------------------------------------ structure

    private Object block(int indent) {
        Line l = lines.get(pos);
        return l.text().equals("-") || l.text().startsWith("- ") ? list(indent) : map(indent);
    }

    private Map<String, Object> map(int indent) {
        Map<String, Object> map = new LinkedHashMap<>();
        while (pos < lines.size() && lines.get(pos).indent() == indent) {
            Line l = lines.get(pos);
            Matcher m = KEY.matcher(l.text());
            if (!m.matches()) {
                throw new YamlError(l.no(), "expected 'key: value', found: " + l.text());
            }
            String key = m.group(1);
            if (map.containsKey(key)) {
                throw new YamlError(l.no(), "duplicate key '" + key + "'");
            }
            pos++;
            String value = m.group(2);
            if (value == null) {
                if (pos < lines.size() && lines.get(pos).indent() > indent) {
                    map.put(key, block(lines.get(pos).indent()));
                } else {
                    throw new YamlError(l.no(), "'" + key + ":' has no value (write \"\" or [])");
                }
            } else {
                map.put(key, scalarOrFlowList(value, l.no()));
            }
        }
        if (pos < lines.size() && lines.get(pos).indent() > indent) {
            throw new YamlError(lines.get(pos).no(), "unexpected indentation");
        }
        return map;
    }

    private List<Object> list(int indent) {
        List<Object> list = new ArrayList<>();
        while (pos < lines.size() && lines.get(pos).indent() == indent) {
            Line l = lines.get(pos);
            if (!l.text().startsWith("- ")) {
                throw new YamlError(l.no(), "list items must be written as '- value'");
            }
            list.add(scalar(l.text().substring(2).trim(), l.no()));
            pos++;
        }
        if (pos < lines.size() && lines.get(pos).indent() > indent) {
            throw new YamlError(lines.get(pos).no(), "unexpected indentation");
        }
        return list;
    }

    // ------------------------------------------------------------------------------------------------ scalars

    private static Object scalarOrFlowList(String text, int no) {
        String t = text.trim();
        if (!t.startsWith("[")) {
            return scalar(t, no);
        }
        if (!t.endsWith("]")) {
            throw new YamlError(no, "unterminated [ list");
        }
        String inner = t.substring(1, t.length() - 1).trim();
        List<Object> out = new ArrayList<>();
        if (inner.isEmpty()) {
            return out;
        }
        for (String part : splitOutsideQuotes(inner, no)) {
            out.add(scalar(part.trim(), no));
        }
        return out;
    }

    private static List<String> splitOutsideQuotes(String s, int no) {
        List<String> parts = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        boolean dq = false;
        boolean sq = false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (dq) {
                cur.append(c);
                if (c == '\\' && i + 1 < s.length()) {
                    cur.append(s.charAt(++i));
                } else if (c == '"') {
                    dq = false;
                }
            } else if (sq) {
                cur.append(c);
                if (c == '\'') {
                    sq = false;
                }
            } else if (c == ',') {
                parts.add(cur.toString());
                cur.setLength(0);
            } else {
                if (c == '"') {
                    dq = true;
                } else if (c == '\'') {
                    sq = true;
                } else if (c == '[' || c == ']' || c == '{' || c == '}') {
                    throw new YamlError(no, "nested collections are not supported");
                }
                cur.append(c);
            }
        }
        parts.add(cur.toString());
        return parts;
    }

    private static Object scalar(String t, int no) {
        if (t.isEmpty()) {
            throw new YamlError(no, "empty value");
        }
        char first = t.charAt(0);
        if (first == '"') {
            return doubleQuoted(t, no);
        }
        if (first == '\'') {
            return singleQuoted(t, no);
        }
        if ("[]{}&*!|>%@`,?".indexOf(first) >= 0) {
            throw new YamlError(no, "'" + first + "' cannot start an unquoted value; put the value in quotes");
        }
        if (t.contains(": ") || t.endsWith(":")) {
            throw new YamlError(no, "an unquoted value must not contain ': '; quote it: " + t);
        }
        if (t.equals("true") || t.equals("false")) {
            return Boolean.valueOf(t);
        }
        if (AMBIGUOUS.contains(t.toLowerCase(Locale.ROOT))) {
            throw new YamlError(no, "'" + t + "' means a boolean or null to YAML 1.1; quote it");
        }
        if (INTEGER.matcher(t).matches()) {
            long v = Long.parseLong(t);
            return v >= Integer.MIN_VALUE && v <= Integer.MAX_VALUE ? (Object) Integer.valueOf((int) v) : (Object) v;
        }
        return t;
    }

    private static String doubleQuoted(String t, int no) {
        StringBuilder out = new StringBuilder();
        int i = 1;
        while (i < t.length()) {
            char c = t.charAt(i++);
            if (c == '"') {
                if (i != t.length()) {
                    throw new YamlError(no, "text after the closing quote");
                }
                return out.toString();
            }
            if (c == '\\') {
                if (i >= t.length()) {
                    break;
                }
                char e = t.charAt(i++);
                switch (e) {
                    case '\\':
                    case '"':
                        out.append(e);
                        break;
                    case 'n':
                        out.append('\n');
                        break;
                    default:
                        throw new YamlError(no, "unsupported escape \\" + e);
                }
            } else {
                out.append(c);
            }
        }
        throw new YamlError(no, "unterminated quote");
    }

    private static String singleQuoted(String t, int no) {
        StringBuilder out = new StringBuilder();
        int i = 1;
        while (i < t.length()) {
            char c = t.charAt(i++);
            if (c == '\'') {
                if (i < t.length() && t.charAt(i) == '\'') {
                    out.append('\'');
                    i++;
                } else if (i == t.length()) {
                    return out.toString();
                } else {
                    throw new YamlError(no, "text after the closing quote");
                }
            } else {
                out.append(c);
            }
        }
        throw new YamlError(no, "unterminated quote");
    }
}
