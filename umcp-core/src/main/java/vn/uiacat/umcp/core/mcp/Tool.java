package vn.uiacat.umcp.core.mcp;

import java.util.Map;

/**
 * One tool exposed to AI clients. Implementations may come from the Paper adapter, from other plugins (through the
 * registry) or from tests. {@link #call} runs on a worker thread and must reach game state only through
 * {@link ToolContext#onGameThread}.
 */
public interface Tool {
    /** 1-128 characters from {@code A-Z a-z 0-9 _ - .}. */
    String name();

    /** Human-readable title, or {@code null}. */
    default String title() {
        return null;
    }

    String description();

    /** Permission group id (for example {@code read}, {@code player}, {@code world}). */
    String group();

    /** JSON Schema of the arguments; the root must be {@code {"type":"object"}}. */
    Map<String, Object> inputSchema();

    /** Behaviour hints ({@code readOnlyHint}, {@code destructiveHint}, ...), or {@code null}. */
    default Map<String, Object> annotations() {
        return null;
    }

    ToolResult call(ToolContext context, Map<String, Object> arguments) throws Exception;
}
