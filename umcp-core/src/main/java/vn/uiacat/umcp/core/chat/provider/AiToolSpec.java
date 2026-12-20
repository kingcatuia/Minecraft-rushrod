package vn.uiacat.umcp.core.chat.provider;

import java.util.Map;

/**
 * A tool as offered to a model. {@code name} is the provider-safe alias (see {@link ToolNames}); the schema is the
 * tool's JSON Schema as published by the MCP registry, which each adapter adapts to what its provider accepts.
 */
public record AiToolSpec(String name, String description, Map<String, Object> schema) {
}
