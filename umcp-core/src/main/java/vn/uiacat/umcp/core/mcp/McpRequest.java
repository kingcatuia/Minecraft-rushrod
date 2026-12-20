package vn.uiacat.umcp.core.mcp;

/**
 * One inbound MCP HTTP POST, already authenticated by the transport.
 *
 * @param body                   the raw JSON body
 * @param protocolHeader         {@code MCP-Protocol-Version}, or null
 * @param duplicateRoutingHeader true if any of the routing headers appeared more than once
 * @param methodHeader           {@code Mcp-Method}, or null
 * @param nameHeader             {@code Mcp-Name}, or null
 * @param sessionId              {@code Mcp-Session-Id} (or the legacy SSE {@code sessionId}), or null
 * @param generation             credential generation the request authenticated under
 * @param clientIp               resolved client address (for audit and approvals)
 */
public record McpRequest(String body, String protocolHeader, boolean duplicateRoutingHeader, String methodHeader,
                         String nameHeader, String sessionId, long generation, String clientIp) {
}
