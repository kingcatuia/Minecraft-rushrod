package vn.uiacat.umcp.core.mcp;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import vn.uiacat.umcp.core.Text;
import vn.uiacat.umcp.core.json.Json;

/** What a tool returns: text for the model, optional structured data, and an error flag. */
public final class ToolResult {
    private final String text;
    private final Object structured;
    private final boolean error;

    private ToolResult(String text, Object structured, boolean error) {
        this.text = text;
        this.structured = structured;
        this.error = error;
    }

    public static ToolResult text(String text) {
        return new ToolResult(text, null, false);
    }

    /** Structured data; the text block is the same data serialized (clients that ignore structuredContent still see it). */
    public static ToolResult data(Map<String, Object> structured) {
        return new ToolResult(Json.write(structured), structured, false);
    }

    public static ToolResult data(String summary, Map<String, Object> structured) {
        return new ToolResult(summary, structured, false);
    }

    public static ToolResult error(String message) {
        return new ToolResult(message, null, true);
    }

    public boolean isError() {
        return error;
    }

    public String text() {
        return text;
    }

    public Object structured() {
        return structured;
    }

    /** The {@code CallToolResult} body (without era-specific additions). */
    public Map<String, Object> toMap(int maxChars) {
        String body = text == null ? "" : text;
        Object struct = structured;
        if (body.length() > maxChars) {
            body = Text.cut(body, maxChars) + "\n[output truncated at " + maxChars + " characters]";
            struct = null;
        }
        List<Object> content = new ArrayList<>();
        content.add(Json.obj("type", "text", "text", body));
        Map<String, Object> out = Json.obj("content", content, "isError", error);
        if (struct != null) {
            out.put("structuredContent", struct);
        }
        return out;
    }
}
