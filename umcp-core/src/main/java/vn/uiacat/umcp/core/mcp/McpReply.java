package vn.uiacat.umcp.core.mcp;

import vn.uiacat.umcp.core.json.Json;

/**
 * The engine's answer to one POST.
 *
 * @param status    HTTP status
 * @param body      JSON body, or null for an empty body (202)
 * @param sessionId value for the {@code Mcp-Session-Id} response header, or null
 */
public record McpReply(int status, String body, String sessionId) {
    public static McpReply json(int status, Object json) {
        return new McpReply(status, Json.write(json), null);
    }

    public static McpReply accepted() {
        return new McpReply(202, null, null);
    }

    public McpReply withSession(String id) {
        return new McpReply(status, body, id);
    }
}
