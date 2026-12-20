package vn.uiacat.umcp.core.mcp;

import java.util.List;

/**
 * MCP protocol revisions this gateway speaks. There are two "eras":
 * <ul>
 *   <li><b>handshake era</b> (2024-11-05 .. 2025-11-25): {@code initialize} + {@code Mcp-Session-Id} sessions;</li>
 *   <li><b>modern era</b> (2026-07-28): stateless, every request carries its own {@code _meta} envelope.</li>
 * </ul>
 */
public final class ProtocolVersions {
    public static final String V2024_11_05 = "2024-11-05";
    public static final String V2025_03_26 = "2025-03-26";
    public static final String V2025_06_18 = "2025-06-18";
    public static final String V2025_11_25 = "2025-11-25";
    public static final String V2026_07_28 = "2026-07-28";

    public static final List<String> HANDSHAKE = List.of(V2024_11_05, V2025_03_26, V2025_06_18, V2025_11_25);
    public static final List<String> MODERN = List.of(V2026_07_28);
    public static final String LATEST_HANDSHAKE = V2025_11_25;

    public static final String META_PROTOCOL_VERSION = "io.modelcontextprotocol/protocolVersion";
    public static final String META_CLIENT_INFO = "io.modelcontextprotocol/clientInfo";
    public static final String META_CLIENT_CAPABILITIES = "io.modelcontextprotocol/clientCapabilities";
    public static final String META_SERVER_INFO = "io.modelcontextprotocol/serverInfo";

    private ProtocolVersions() {
    }

    public static boolean isHandshake(String version) {
        return version != null && HANDSHAKE.contains(version);
    }

    public static boolean isModern(String version) {
        return version != null && MODERN.contains(version);
    }

    /** The version to answer an {@code initialize} with: the client's if we speak it, else our newest. */
    public static String negotiateHandshake(String requested) {
        return isHandshake(requested) ? requested : LATEST_HANDSHAKE;
    }
}
