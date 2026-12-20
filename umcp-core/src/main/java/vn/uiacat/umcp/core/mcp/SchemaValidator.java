package vn.uiacat.umcp.core.mcp;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;
import vn.uiacat.umcp.core.json.Json;

/**
 * Validates tool arguments against the subset of JSON Schema that tool definitions use:
 * type, enum, properties, required, additionalProperties, items, min/maxItems, min/maxLength, pattern,
 * minimum/maximum. Unknown keywords are ignored. Returns human-readable problems (at most {@link #MAX_ERRORS}).
 */
public final class SchemaValidator {
    public static final int MAX_ERRORS = 8;

    private SchemaValidator() {
    }

    public static List<String> validate(Map<String, Object> schema, Object value) {
        List<String> errors = new ArrayList<>();
        check(schema, value, "arguments", errors, 0);
        return errors;
    }

    private static void check(Map<String, Object> schema, Object v, String path, List<String> errs, int depth) {
        if (errs.size() >= MAX_ERRORS || depth > 32 || schema == null) {
            return;
        }
        Object type = schema.get("type");
        if (type != null && !typeMatches(type, v)) {
            errs.add(path + ": expected " + describeType(type) + " but got " + jsonType(v));
            return;
        }
        List<Object> options = Json.asArray(schema.get("enum"));
        if (options != null && !containsValue(options, v)) {
            errs.add(path + ": must be one of " + Json.write(options));
            return;
        }
        if (v instanceof String) {
            String s = (String) v;
            Long min = Json.asLong(schema.get("minLength"));
            Long max = Json.asLong(schema.get("maxLength"));
            int len = s.codePointCount(0, s.length());
            if (min != null && len < min) {
                errs.add(path + ": must be at least " + min + " characters");
            }
            if (max != null && len > max) {
                errs.add(path + ": must be at most " + max + " characters");
            }
            String pattern = Json.asString(schema.get("pattern"));
            if (pattern != null) {
                try {
                    if (!Pattern.compile(pattern).matcher(s).find()) {
                        errs.add(path + ": does not match the required pattern");
                    }
                } catch (PatternSyntaxException ignored) {
                    // a broken pattern in a tool definition must not make every call fail
                }
            }
        } else if (v instanceof Number && !(v instanceof Boolean)) {
            double d = ((Number) v).doubleValue();
            Double min = Json.asDouble(schema.get("minimum"));
            Double max = Json.asDouble(schema.get("maximum"));
            if (min != null && d < min) {
                errs.add(path + ": must be >= " + schema.get("minimum"));
            }
            if (max != null && d > max) {
                errs.add(path + ": must be <= " + schema.get("maximum"));
            }
        } else if (v instanceof Map) {
            Map<String, Object> obj = Json.asObject(v);
            Map<String, Object> props = Json.asObject(schema.get("properties"));
            List<Object> required = Json.asArray(schema.get("required"));
            if (required != null) {
                for (Object r : required) {
                    if (r instanceof String && !obj.containsKey(r)) {
                        errs.add(path + ": missing required property '" + r + "'");
                    }
                }
            }
            Object additional = schema.get("additionalProperties");
            for (Map.Entry<String, Object> e : obj.entrySet()) {
                Map<String, Object> sub = props == null ? null : Json.asObject(props.get(e.getKey()));
                if (sub != null) {
                    check(sub, e.getValue(), path + "." + e.getKey(), errs, depth + 1);
                } else if (Boolean.FALSE.equals(additional)) {
                    errs.add(path + ": unexpected property '" + e.getKey() + "'");
                } else if (additional instanceof Map) {
                    check(Json.asObject(additional), e.getValue(), path + "." + e.getKey(), errs, depth + 1);
                }
                if (errs.size() >= MAX_ERRORS) {
                    return;
                }
            }
        } else if (v instanceof List) {
            List<Object> list = Json.asArray(v);
            Long min = Json.asLong(schema.get("minItems"));
            Long max = Json.asLong(schema.get("maxItems"));
            if (min != null && list.size() < min) {
                errs.add(path + ": needs at least " + min + " items");
            }
            if (max != null && list.size() > max) {
                errs.add(path + ": allows at most " + max + " items");
            }
            Map<String, Object> items = Json.asObject(schema.get("items"));
            if (items != null) {
                for (int i = 0; i < list.size() && errs.size() < MAX_ERRORS; i++) {
                    check(items, list.get(i), path + "[" + i + "]", errs, depth + 1);
                }
            }
        }
    }

    private static boolean typeMatches(Object type, Object v) {
        if (type instanceof List) {
            for (Object t : (List<?>) type) {
                if (typeMatches(t, v)) {
                    return true;
                }
            }
            return false;
        }
        String t = String.valueOf(type);
        switch (t) {
            case "string":
                return v instanceof String;
            case "integer":
                return v instanceof Number && Json.asLong(v) != null;
            case "number":
                return v instanceof Number;
            case "boolean":
                return v instanceof Boolean;
            case "object":
                return v instanceof Map;
            case "array":
                return v instanceof List;
            case "null":
                return v == null;
            default:
                return true;
        }
    }

    private static String describeType(Object type) {
        return type instanceof List ? Json.write(type) : String.valueOf(type);
    }

    private static String jsonType(Object v) {
        if (v == null) {
            return "null";
        }
        if (v instanceof String) {
            return "string";
        }
        if (v instanceof Boolean) {
            return "boolean";
        }
        if (v instanceof Number) {
            return Json.asLong(v) != null ? "integer" : "number";
        }
        if (v instanceof Map) {
            return "object";
        }
        return "array";
    }

    private static boolean containsValue(List<Object> options, Object v) {
        for (Object o : options) {
            if (o == null ? v == null : o.equals(v)) {
                return true;
            }
            if (o instanceof Number && v instanceof Number
                    && ((Number) o).doubleValue() == ((Number) v).doubleValue()) {
                return true;
            }
        }
        return false;
    }
}
