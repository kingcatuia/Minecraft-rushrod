package vn.uiacat.umcp.core.json;

import java.lang.reflect.Array;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.temporal.TemporalAccessor;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Small, strict, dependency-free JSON codec (RFC 8259).
 *
 * <p>Parsed values are {@code Map<String,Object>} (insertion ordered), {@code List<Object>}, {@code String},
 * {@code Long} (integers that fit) or {@code Double}, {@code Boolean} and {@code null}.
 * Duplicate object keys, trailing commas, comments and nesting deeper than {@link #MAX_DEPTH} are rejected.
 */
public final class Json {
    public static final int MAX_DEPTH = 64;

    private Json() {
    }

    // ------------------------------------------------------------------ parsing

    public static Object parse(String text) throws JsonException {
        if (text == null) {
            throw new JsonException("null input");
        }
        return new Parser(text).parseDocument();
    }

    @SuppressWarnings("unchecked")
    public static Map<String, Object> parseObject(String text) throws JsonException {
        Object value = parse(text);
        if (!(value instanceof Map)) {
            throw new JsonException("expected a JSON object");
        }
        return (Map<String, Object>) value;
    }

    // ------------------------------------------------------------------ writing

    public static String write(Object value) {
        StringBuilder sb = new StringBuilder(128);
        writeValue(sb, value, 0, false);
        return sb.toString();
    }

    public static String writePretty(Object value) {
        StringBuilder sb = new StringBuilder(256);
        writeValue(sb, value, 0, true);
        return sb.toString();
    }

    // ------------------------------------------------------------------ builders / accessors

    /** Builds an insertion-ordered object from alternating key/value arguments. */
    public static Map<String, Object> obj(Object... keyValues) {
        if (keyValues.length % 2 != 0) {
            throw new IllegalArgumentException("obj() needs key/value pairs");
        }
        Map<String, Object> map = new LinkedHashMap<>();
        for (int i = 0; i < keyValues.length; i += 2) {
            map.put(String.valueOf(keyValues[i]), keyValues[i + 1]);
        }
        return map;
    }

    public static List<Object> arr(Object... items) {
        return new ArrayList<>(Arrays.asList(items));
    }

    @SuppressWarnings("unchecked")
    public static Map<String, Object> asObject(Object value) {
        return value instanceof Map ? (Map<String, Object>) value : null;
    }

    @SuppressWarnings("unchecked")
    public static List<Object> asArray(Object value) {
        return value instanceof List ? (List<Object>) value : null;
    }

    public static String asString(Object value) {
        return value instanceof String ? (String) value : null;
    }

    public static Long asLong(Object value) {
        if (value instanceof Long) {
            return (Long) value;
        }
        if (value instanceof Integer || value instanceof Short || value instanceof Byte) {
            return ((Number) value).longValue();
        }
        if (value instanceof Double) {
            double d = (Double) value;
            if (!Double.isNaN(d) && !Double.isInfinite(d) && d == Math.rint(d) && Math.abs(d) < 9.0e15) {
                return (long) d;
            }
        }
        return null;
    }

    public static Double asDouble(Object value) {
        return value instanceof Number ? ((Number) value).doubleValue() : null;
    }

    public static Boolean asBoolean(Object value) {
        return value instanceof Boolean ? (Boolean) value : null;
    }

    // ------------------------------------------------------------------ writer internals

    private static void writeValue(StringBuilder sb, Object v, int depth, boolean pretty) {
        if (depth > MAX_DEPTH * 2) {
            throw new IllegalArgumentException("JSON nesting too deep");
        }
        if (v == null) {
            sb.append("null");
        } else if (v instanceof CharSequence || v instanceof Character || v instanceof UUID
                || v instanceof TemporalAccessor) {
            writeString(sb, v.toString());
        } else if (v instanceof Enum<?> e) {
            writeString(sb, e.name());
        } else if (v instanceof Boolean b) {
            sb.append(b ? "true" : "false");
        } else if (v instanceof Number n) {
            writeNumber(sb, n);
        } else if (v instanceof Map<?, ?> map) {
            writeMap(sb, map, depth, pretty);
        } else if (v instanceof Iterable<?> it) {
            List<Object> list = new ArrayList<>();
            for (Object o : it) {
                list.add(o);
            }
            writeList(sb, list, depth, pretty);
        } else if (v.getClass().isArray()) {
            int len = Array.getLength(v);
            List<Object> list = new ArrayList<>(len);
            for (int i = 0; i < len; i++) {
                list.add(Array.get(v, i));
            }
            writeList(sb, list, depth, pretty);
        } else {
            throw new IllegalArgumentException("Cannot serialize " + v.getClass().getName());
        }
    }

    private static void writeMap(StringBuilder sb, Map<?, ?> map, int depth, boolean pretty) {
        if (map.isEmpty()) {
            sb.append("{}");
            return;
        }
        sb.append('{');
        boolean first = true;
        for (Map.Entry<?, ?> e : map.entrySet()) {
            if (!first) {
                sb.append(',');
            }
            first = false;
            if (pretty) {
                newline(sb, depth + 1);
            }
            writeString(sb, String.valueOf(e.getKey()));
            sb.append(pretty ? ": " : ":");
            writeValue(sb, e.getValue(), depth + 1, pretty);
        }
        if (pretty) {
            newline(sb, depth);
        }
        sb.append('}');
    }

    private static void writeList(StringBuilder sb, List<Object> list, int depth, boolean pretty) {
        if (list.isEmpty()) {
            sb.append("[]");
            return;
        }
        sb.append('[');
        boolean first = true;
        for (Object o : list) {
            if (!first) {
                sb.append(',');
            }
            first = false;
            if (pretty) {
                newline(sb, depth + 1);
            }
            writeValue(sb, o, depth + 1, pretty);
        }
        if (pretty) {
            newline(sb, depth);
        }
        sb.append(']');
    }

    private static void newline(StringBuilder sb, int depth) {
        sb.append('\n');
        for (int i = 0; i < depth; i++) {
            sb.append("  ");
        }
    }

    private static void writeNumber(StringBuilder sb, Number n) {
        if (n instanceof Double || n instanceof Float) {
            double d = n.doubleValue();
            if (Double.isNaN(d) || Double.isInfinite(d)) {
                throw new IllegalArgumentException("NaN/Infinity cannot be represented in JSON");
            }
            sb.append(Double.toString(d));
        } else if (n instanceof BigDecimal bd) {
            sb.append(bd.toPlainString());
        } else if (n instanceof BigInteger || n instanceof Long || n instanceof Integer || n instanceof Short
                || n instanceof Byte) {
            sb.append(n);
        } else {
            double d = n.doubleValue();
            if (Double.isNaN(d) || Double.isInfinite(d)) {
                throw new IllegalArgumentException("NaN/Infinity cannot be represented in JSON");
            }
            sb.append(Double.toString(d));
        }
    }

    static void writeString(StringBuilder sb, String s) {
        sb.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"':
                    sb.append("\\\"");
                    break;
                case '\\':
                    sb.append("\\\\");
                    break;
                case '\n':
                    sb.append("\\n");
                    break;
                case '\r':
                    sb.append("\\r");
                    break;
                case '\t':
                    sb.append("\\t");
                    break;
                case '\b':
                    sb.append("\\b");
                    break;
                case '\f':
                    sb.append("\\f");
                    break;
                default:
                    if (c < 0x20 || c == ' ' || c == ' ') {
                        sb.append(String.format("\\u%04x", (int) c));
                    } else if (Character.isHighSurrogate(c)) {
                        if (i + 1 < s.length() && Character.isLowSurrogate(s.charAt(i + 1))) {
                            sb.append(c).append(s.charAt(++i));
                        } else {
                            sb.append(String.format("\\u%04x", (int) c)); // lone surrogate -> keep output valid UTF-8
                        }
                    } else if (Character.isLowSurrogate(c)) {
                        sb.append(String.format("\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
            }
        }
        sb.append('"');
    }

    // ------------------------------------------------------------------ parser

    private static final class Parser {
        private final String s;
        private int i;

        Parser(String s) {
            this.s = s;
        }

        Object parseDocument() throws JsonException {
            if (!s.isEmpty() && s.charAt(0) == '﻿') {
                i = 1;
            }
            skipWs();
            Object v = parseValue(0);
            skipWs();
            if (i != s.length()) {
                throw err("unexpected trailing content");
            }
            return v;
        }

        private JsonException err(String what) {
            return new JsonException(what + " at offset " + i);
        }

        private void skipWs() {
            while (i < s.length()) {
                char c = s.charAt(i);
                if (c == ' ' || c == '\t' || c == '\n' || c == '\r') {
                    i++;
                } else {
                    break;
                }
            }
        }

        private Object parseValue(int depth) throws JsonException {
            if (depth > MAX_DEPTH) {
                throw err("nesting too deep");
            }
            if (i >= s.length()) {
                throw err("unexpected end of input");
            }
            char c = s.charAt(i);
            switch (c) {
                case '{':
                    return parseObjectValue(depth + 1);
                case '[':
                    return parseArrayValue(depth + 1);
                case '"':
                    return parseString();
                case 't':
                    expectWord("true");
                    return Boolean.TRUE;
                case 'f':
                    expectWord("false");
                    return Boolean.FALSE;
                case 'n':
                    expectWord("null");
                    return null;
                default:
                    if (c == '-' || (c >= '0' && c <= '9')) {
                        return parseNumber();
                    }
                    throw err("unexpected character");
            }
        }

        private void expectWord(String word) throws JsonException {
            if (!s.startsWith(word, i)) {
                throw err("invalid literal");
            }
            i += word.length();
        }

        private Map<String, Object> parseObjectValue(int depth) throws JsonException {
            i++; // {
            Map<String, Object> map = new LinkedHashMap<>();
            skipWs();
            if (i < s.length() && s.charAt(i) == '}') {
                i++;
                return map;
            }
            while (true) {
                skipWs();
                if (i >= s.length() || s.charAt(i) != '"') {
                    throw err("expected object key");
                }
                String key = parseString();
                skipWs();
                if (i >= s.length() || s.charAt(i) != ':') {
                    throw err("expected ':'");
                }
                i++;
                skipWs();
                Object value = parseValue(depth);
                if (map.containsKey(key)) {
                    throw err("duplicate object key");
                }
                map.put(key, value);
                skipWs();
                if (i >= s.length()) {
                    throw err("unterminated object");
                }
                char c = s.charAt(i++);
                if (c == ',') {
                    continue;
                }
                if (c == '}') {
                    return map;
                }
                throw err("expected ',' or '}'");
            }
        }

        private List<Object> parseArrayValue(int depth) throws JsonException {
            i++; // [
            List<Object> list = new ArrayList<>();
            skipWs();
            if (i < s.length() && s.charAt(i) == ']') {
                i++;
                return list;
            }
            while (true) {
                skipWs();
                list.add(parseValue(depth));
                skipWs();
                if (i >= s.length()) {
                    throw err("unterminated array");
                }
                char c = s.charAt(i++);
                if (c == ',') {
                    continue;
                }
                if (c == ']') {
                    return list;
                }
                throw err("expected ',' or ']'");
            }
        }

        private String parseString() throws JsonException {
            i++; // opening quote
            StringBuilder sb = null;
            int start = i;
            while (true) {
                if (i >= s.length()) {
                    throw err("unterminated string");
                }
                char c = s.charAt(i);
                if (c == '"') {
                    String result = sb == null ? s.substring(start, i) : sb.append(s, start, i).toString();
                    i++;
                    return result;
                }
                if (c < 0x20) {
                    throw err("control character in string");
                }
                if (c == '\\') {
                    if (sb == null) {
                        sb = new StringBuilder();
                    }
                    sb.append(s, start, i);
                    i++;
                    if (i >= s.length()) {
                        throw err("unterminated escape");
                    }
                    char e = s.charAt(i++);
                    switch (e) {
                        case '"':
                            sb.append('"');
                            break;
                        case '\\':
                            sb.append('\\');
                            break;
                        case '/':
                            sb.append('/');
                            break;
                        case 'b':
                            sb.append('\b');
                            break;
                        case 'f':
                            sb.append('\f');
                            break;
                        case 'n':
                            sb.append('\n');
                            break;
                        case 'r':
                            sb.append('\r');
                            break;
                        case 't':
                            sb.append('\t');
                            break;
                        case 'u':
                            if (i + 4 > s.length()) {
                                throw err("truncated unicode escape");
                            }
                            int code = 0;
                            for (int k = 0; k < 4; k++) {
                                int d = Character.digit(s.charAt(i + k), 16);
                                if (d < 0) {
                                    throw err("invalid unicode escape");
                                }
                                code = code * 16 + d;
                            }
                            i += 4;
                            if (Character.isHighSurrogate((char) code)) {
                                if (i + 6 > s.length() || s.charAt(i) != '\\' || s.charAt(i + 1) != 'u') {
                                    throw err("unpaired surrogate in unicode escape");
                                }
                                int low = 0;
                                for (int k = 0; k < 4; k++) {
                                    int d = Character.digit(s.charAt(i + 2 + k), 16);
                                    if (d < 0) {
                                        throw err("invalid unicode escape");
                                    }
                                    low = low * 16 + d;
                                }
                                if (!Character.isLowSurrogate((char) low)) {
                                    throw err("unpaired surrogate in unicode escape");
                                }
                                i += 6;
                                sb.append((char) code).append((char) low);
                            } else if (Character.isLowSurrogate((char) code)) {
                                throw err("unpaired surrogate in unicode escape");
                            } else {
                                sb.append((char) code);
                            }
                            break;
                        default:
                            throw err("invalid escape");
                    }
                    start = i;
                } else {
                    i++;
                }
            }
        }

        private Object parseNumber() throws JsonException {
            int start = i;
            if (s.charAt(i) == '-') {
                i++;
            }
            if (i >= s.length()) {
                throw err("invalid number");
            }
            if (s.charAt(i) == '0') {
                i++;
            } else if (s.charAt(i) >= '1' && s.charAt(i) <= '9') {
                while (i < s.length() && Character.isDigit(s.charAt(i)) && s.charAt(i) < 128) {
                    i++;
                }
            } else {
                throw err("invalid number");
            }
            boolean integral = true;
            if (i < s.length() && s.charAt(i) == '.') {
                integral = false;
                i++;
                int digits = 0;
                while (i < s.length() && s.charAt(i) >= '0' && s.charAt(i) <= '9') {
                    i++;
                    digits++;
                }
                if (digits == 0) {
                    throw err("invalid number");
                }
            }
            if (i < s.length() && (s.charAt(i) == 'e' || s.charAt(i) == 'E')) {
                integral = false;
                i++;
                if (i < s.length() && (s.charAt(i) == '+' || s.charAt(i) == '-')) {
                    i++;
                }
                int digits = 0;
                while (i < s.length() && s.charAt(i) >= '0' && s.charAt(i) <= '9') {
                    i++;
                    digits++;
                }
                if (digits == 0) {
                    throw err("invalid number");
                }
            }
            String text = s.substring(start, i);
            if (integral) {
                try {
                    return Long.parseLong(text);
                } catch (NumberFormatException e) {
                    // falls through to double for values beyond the long range
                }
            }
            double d;
            try {
                d = Double.parseDouble(text);
            } catch (NumberFormatException e) {
                throw err("invalid number");
            }
            if (Double.isInfinite(d)) {
                throw err("number out of range");
            }
            return d;
        }
    }
}
