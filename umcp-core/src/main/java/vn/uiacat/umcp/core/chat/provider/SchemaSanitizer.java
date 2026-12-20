package vn.uiacat.umcp.core.chat.provider;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import vn.uiacat.umcp.core.json.Json;

/** Adapts MCP tool input schemas (JSON Schema) to what a provider accepts. */
public final class SchemaSanitizer {
    private static final Set<String> GEMINI_KEYS = Set.of("type", "description", "enum", "properties", "required",
            "items", "minimum", "maximum", "minItems", "maxItems", "nullable", "format");
    private static final Set<String> GEMINI_FORMATS = Set.of("enum", "date-time");

    private SchemaSanitizer() {
    }

    /** A deep copy without the keywords that are meaningless in a tool declaration ({@code $schema}, {@code $id}). */
    public static Map<String, Object> generic(Map<String, Object> schema) {
        Map<String, Object> copy = copyMap(schema == null ? Map.of() : schema);
        copy.remove("$schema");
        copy.remove("$id");
        if (!"object".equals(copy.get("type"))) {
            copy.put("type", "object");
        }
        if (!(copy.get("properties") instanceof Map)) {
            copy.put("properties", new LinkedHashMap<String, Object>());
        }
        return copy;
    }

    /**
     * Gemini accepts a subset of OpenAPI schema. Unsupported keywords are dropped; {@code anyOf}/{@code oneOf}
     * collapse to their single non-null branch if there is one and to a plain string otherwise. Returns
     * {@code null} for a tool without parameters (Gemini rejects an empty object schema).
     */
    public static Map<String, Object> gemini(Map<String, Object> schema) {
        if (schema == null) {
            return null;
        }
        Map<String, Object> out = geminiNode(schema);
        Object props = out.get("properties");
        if (!(props instanceof Map) || ((Map<?, ?>) props).isEmpty()) {
            return null;
        }
        out.put("type", "object");
        return out;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> geminiNode(Map<String, Object> node) {
        Map<String, Object> in = node;
        for (String key : new String[] {"anyOf", "oneOf"}) {
            Object variants = in.get(key);
            if (variants instanceof List) {
                Map<String, Object> only = null;
                int count = 0;
                boolean sawNull = false;
                for (Object v : (List<Object>) variants) {
                    Map<String, Object> m = Json.asObject(v);
                    if (m == null) {
                        continue;
                    }
                    if ("null".equals(m.get("type"))) {
                        sawNull = true;
                    } else {
                        only = m;
                        count++;
                    }
                }
                Map<String, Object> merged = new LinkedHashMap<>(in);
                merged.remove(key);
                if (count == 1) {
                    merged.putAll(only);
                    if (sawNull) {
                        merged.put("nullable", Boolean.TRUE);
                    }
                } else {
                    // several different shapes (or none): the only honest common denominator is a string
                    merged.remove("properties");
                    merged.remove("items");
                    merged.remove("required");
                    merged.put("type", "string");
                }
                in = merged;
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        for (Map.Entry<String, Object> e : in.entrySet()) {
            String k = e.getKey();
            Object v = e.getValue();
            if (!GEMINI_KEYS.contains(k)) {
                continue;
            }
            switch (k) {
                case "type":
                    if (v instanceof List) {
                        String chosen = null;
                        boolean nullable = false;
                        for (Object t : (List<Object>) v) {
                            if ("null".equals(t)) {
                                nullable = true;
                            } else if (chosen == null && t instanceof String) {
                                chosen = (String) t;
                            }
                        }
                        out.put("type", chosen == null ? "string" : chosen);
                        if (nullable) {
                            out.put("nullable", Boolean.TRUE);
                        }
                    } else if (v instanceof String) {
                        out.put("type", v);
                    }
                    break;
                case "format":
                    if (v instanceof String && GEMINI_FORMATS.contains(v)) {
                        out.put(k, v);
                    }
                    break;
                case "properties":
                    if (v instanceof Map) {
                        Map<String, Object> props = new LinkedHashMap<>();
                        for (Map.Entry<String, Object> p : ((Map<String, Object>) v).entrySet()) {
                            Map<String, Object> child = Json.asObject(p.getValue());
                            // a property whose schema is not an object (e.g. "true") still needs a type for Gemini
                            props.put(p.getKey(), geminiNode(child == null ? new LinkedHashMap<String, Object>()
                                    : child));
                        }
                        out.put("properties", props);
                    }
                    break;
                case "items":
                    if (v instanceof Map) {
                        out.put("items", geminiNode((Map<String, Object>) v));
                    }
                    break;
                case "required":
                    break; // filled in below, once the properties are known
                case "enum":
                    break; // decided below, once the type is known
                default:
                    out.put(k, v);
            }
        }
        Object required = in.get("required");
        Object props = out.get("properties");
        if (required instanceof List && props instanceof Map) {
            List<Object> kept = new ArrayList<>();
            for (Object r : (List<Object>) required) {
                if (r instanceof String && ((Map<String, Object>) props).containsKey(r)) {
                    kept.add(r);
                }
            }
            if (!kept.isEmpty()) {
                out.put("required", kept);
            }
        }
        if (!out.containsKey("type")) {
            out.put("type", out.containsKey("properties") ? "object" : "string");
        }
        Object values = in.get("enum");
        if (values instanceof List && !((List<Object>) values).isEmpty()) {
            if ("string".equals(out.get("type"))) {
                List<Object> strings = new ArrayList<>();
                for (Object o : (List<Object>) values) {
                    if (o != null) { // a null choice is expressed by "nullable", not by the enum
                        strings.add(String.valueOf(o));
                    }
                }
                out.put("enum", strings);
            } else {
                // Gemini documents "enum" for strings only: keep the real type and say the choices in words
                StringBuilder choices = new StringBuilder();
                for (Object o : (List<Object>) values) {
                    if (o == null) {
                        continue;
                    }
                    if (choices.length() > 0) {
                        choices.append(", ");
                    }
                    choices.append(o);
                }
                String d = out.get("description") instanceof String ? ((String) out.get("description")).strip() : "";
                out.put("description", (d.isEmpty() ? "" : d + " ") + "Allowed values: " + choices + ".");
            }
        }
        return out;
    }

    private static Map<String, Object> copyMap(Map<String, Object> m) {
        try {
            return Json.parseObject(Json.write(m));
        } catch (vn.uiacat.umcp.core.json.JsonException e) {
            throw new IllegalArgumentException("tool schema is not serialisable", e);
        }
    }
}
