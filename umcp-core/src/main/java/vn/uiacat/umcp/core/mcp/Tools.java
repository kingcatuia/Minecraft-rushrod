package vn.uiacat.umcp.core.mcp;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import vn.uiacat.umcp.core.json.Json;

/** Concise builders for {@link Tool} implementations and their JSON Schemas. */
public final class Tools {
    private Tools() {
    }

    @FunctionalInterface
    public interface Handler {
        ToolResult handle(ToolContext context, Map<String, Object> arguments) throws Exception;
    }

    /** See {@link Tool#precheck}. */
    @FunctionalInterface
    public interface Precheck {
        void check(ToolContext context, Map<String, Object> arguments) throws Exception;
    }

    public static Builder define(String name) {
        return new Builder(name);
    }

    public static SchemaBuilder schema() {
        return new SchemaBuilder();
    }

    public static final class Builder {
        private final String name;
        private String title;
        private String description = "";
        private String group = "read";
        private Map<String, Object> schema = new SchemaBuilder().build();
        private final Map<String, Object> annotations = new LinkedHashMap<>();
        private Handler handler;
        private Precheck precheck;

        private Builder(String name) {
            this.name = name;
        }

        public Builder title(String value) {
            this.title = value;
            return this;
        }

        public Builder description(String value) {
            this.description = value;
            return this;
        }

        public Builder group(String value) {
            this.group = value;
            return this;
        }

        public Builder schema(Map<String, Object> value) {
            this.schema = value;
            return this;
        }

        /** The tool never changes anything (clients may skip confirmation prompts for it). */
        public Builder readOnly() {
            annotations.put("readOnlyHint", true);
            annotations.put("openWorldHint", false);
            return this;
        }

        /** The tool changes the game. {@code destructive}: may remove or overwrite things; {@code idempotent}: repeating has no extra effect. */
        public Builder write(boolean destructive, boolean idempotent) {
            annotations.put("readOnlyHint", false);
            annotations.put("destructiveHint", destructive);
            annotations.put("idempotentHint", idempotent);
            annotations.put("openWorldHint", false);
            return this;
        }

        public Builder handler(Handler value) {
            this.handler = value;
            return this;
        }

        /** Refusals that come before any approval request; see {@link Tool#precheck}. */
        public Builder precheck(Precheck value) {
            this.precheck = value;
            return this;
        }

        public Tool build() {
            Objects.requireNonNull(handler, "handler");
            final Map<String, Object> ann = annotations.isEmpty() ? null : new LinkedHashMap<>(annotations);
            final String n = name;
            final String t = title;
            final String d = description;
            final String g = group;
            final Map<String, Object> s = schema;
            final Handler h = handler;
            final Precheck pre = precheck;
            return new Tool() {
                @Override
                public String name() {
                    return n;
                }

                @Override
                public String title() {
                    return t;
                }

                @Override
                public String description() {
                    return d;
                }

                @Override
                public String group() {
                    return g;
                }

                @Override
                public Map<String, Object> inputSchema() {
                    return s;
                }

                @Override
                public Map<String, Object> annotations() {
                    return ann;
                }

                @Override
                public void precheck(ToolContext context, Map<String, Object> arguments) throws Exception {
                    if (pre != null) {
                        pre.check(context, arguments);
                    }
                }

                @Override
                public ToolResult call(ToolContext context, Map<String, Object> arguments) throws Exception {
                    return h.handle(context, arguments);
                }
            };
        }
    }

    /** Builds an {@code {"type":"object"}} schema with {@code additionalProperties:false}. */
    public static final class SchemaBuilder {
        private final Map<String, Object> props = new LinkedHashMap<>();
        private final List<Object> required = new ArrayList<>();

        public SchemaBuilder string(String name, String description, boolean isRequired) {
            return string(name, description, isRequired, null, null);
        }

        public SchemaBuilder string(String name, String description, boolean isRequired, Integer minLength,
                                    Integer maxLength) {
            Map<String, Object> p = Json.obj("type", "string", "description", description);
            if (minLength != null) {
                p.put("minLength", (long) minLength);
            }
            if (maxLength != null) {
                p.put("maxLength", (long) maxLength);
            }
            return add(name, p, isRequired);
        }

        public SchemaBuilder integer(String name, String description, boolean isRequired, Long min, Long max) {
            Map<String, Object> p = Json.obj("type", "integer", "description", description);
            if (min != null) {
                p.put("minimum", min);
            }
            if (max != null) {
                p.put("maximum", max);
            }
            return add(name, p, isRequired);
        }

        public SchemaBuilder number(String name, String description, boolean isRequired) {
            return add(name, Json.obj("type", "number", "description", description), isRequired);
        }

        public SchemaBuilder bool(String name, String description, boolean isRequired) {
            return add(name, Json.obj("type", "boolean", "description", description), isRequired);
        }

        public SchemaBuilder enumeration(String name, String description, boolean isRequired, String... values) {
            List<Object> options = new ArrayList<>(List.of((Object[]) values));
            return add(name, Json.obj("type", "string", "description", description, "enum", options), isRequired);
        }

        private SchemaBuilder add(String name, Map<String, Object> property, boolean isRequired) {
            props.put(name, property);
            if (isRequired) {
                required.add(name);
            }
            return this;
        }

        public Map<String, Object> build() {
            Map<String, Object> schema = Json.obj("type", "object");
            if (!props.isEmpty()) {
                schema.put("properties", new LinkedHashMap<>(props));
                if (!required.isEmpty()) {
                    schema.put("required", new ArrayList<>(required));
                }
            }
            schema.put("additionalProperties", Boolean.FALSE);
            return schema;
        }
    }
}
