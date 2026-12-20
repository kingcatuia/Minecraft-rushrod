package vn.uiacat.umcp.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static vn.uiacat.umcp.core.TestSupport.PROTOCOL;
import static vn.uiacat.umcp.core.TestSupport.call;
import static vn.uiacat.umcp.core.TestSupport.handshake;
import static vn.uiacat.umcp.core.TestSupport.initializeBody;
import static vn.uiacat.umcp.core.TestSupport.listTools;
import static vn.uiacat.umcp.core.TestSupport.post;
import static vn.uiacat.umcp.core.TestSupport.rpc;
import static vn.uiacat.umcp.core.TestSupport.toolIsError;
import static vn.uiacat.umcp.core.TestSupport.toolText;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.Test;
import vn.uiacat.umcp.core.TestSupport.Harness;
import vn.uiacat.umcp.core.TestSupport.Response;
import vn.uiacat.umcp.core.TestSupport.SseClient;
import vn.uiacat.umcp.core.TestSupport.SseEvent;
import vn.uiacat.umcp.core.json.Json;
import vn.uiacat.umcp.core.mcp.ToolResult;
import vn.uiacat.umcp.core.mcp.Tools;

/** MCP protocol behaviour over real HTTP: handshake, dynamic tools, both protocol eras and the legacy SSE flow. */
public class ProtocolTest {

    private static List<String> names(Response listResponse) {
        List<String> out = new ArrayList<>();
        for (Object o : Json.asArray(listResponse.result().get("tools"))) {
            out.add(Json.asString(Json.asObject(o).get("name")));
        }
        return out;
    }

    private static Map<String, Object> tool(Response listResponse, String name) {
        for (Object o : Json.asArray(listResponse.result().get("tools"))) {
            if (name.equals(Json.asString(Json.asObject(o).get("name")))) {
                return Json.asObject(o);
            }
        }
        return null;
    }

    @Test
    public void initializeAdvertisesServerInfoToolsAndInstructions() {
        try (Harness h = Harness.start()) {
            Response r = post(h.url(), h.token, initializeBody());
            assertEquals(200, r.status());
            Map<String, Object> result = r.result();
            assertEquals(PROTOCOL, result.get("protocolVersion"));
            assertNotNull(Json.asObject(result.get("capabilities")).get("tools"));
            assertEquals("universal-minecraft-mcp", Json.asObject(result.get("serverInfo")).get("name"));
            assertTrue(Json.asString(result.get("instructions")).contains("approval"));
        }
    }

    @Test
    public void olderClientsGetTheirOwnProtocolVersionAndUnknownOnesGetOurs() {
        try (Harness h = Harness.start()) {
            String old = rpc(1, "initialize", Json.obj("protocolVersion", "2024-11-05", "capabilities", Json.obj(),
                    "clientInfo", Json.obj("name", "old", "version", "1")));
            assertEquals("2024-11-05", post(h.url(), h.token, old).result().get("protocolVersion"));
            String future = rpc(1, "initialize", Json.obj("protocolVersion", "1999-01-01", "capabilities",
                    Json.obj(), "clientInfo", Json.obj("name", "x", "version", "1")));
            Response r = post(h.url(), h.token, future);
            assertEquals(200, r.status());
            assertTrue(vn.uiacat.umcp.core.mcp.ProtocolVersions.isHandshake(
                    Json.asString(r.result().get("protocolVersion"))));
        }
    }

    @Test
    public void toolListComesFromTheLiveRegistryAndFollowsThePolicy() {
        try (Harness h = Harness.start()) {
            String sid = handshake(h.url(), h.token);
            List<String> before = names(listTools(h.url(), h.token, sid));
            assertTrue(before.containsAll(List.of("test_echo", "test_thread", "test_slow", "test_write")));
            h.core.tools().register(Tools.define("test_added_later").description("added while running")
                    .group("read").readOnly().handler((c, a) -> ToolResult.text("hi")).build());
            assertTrue(names(listTools(h.url(), h.token, sid)).contains("test_added_later"));
            assertTrue(h.core.tools().unregister("test_added_later"));
            assertFalse(names(listTools(h.url(), h.token, sid)).contains("test_added_later"));
        }
        try (Harness h = Harness.start("tools.groups.world.enabled", false)) {
            String sid = handshake(h.url(), h.token);
            assertFalse("a disabled group is hidden", names(listTools(h.url(), h.token, sid)).contains("test_write"));
            Response r = call(h.url(), h.token, sid, 5, "test_write", Json.obj("value", "x"));
            assertTrue("and cannot be called by name either", r.json().get("error") != null || toolIsError(r));
        }
    }

    @Test
    public void listedToolsCarrySchemasAndTheApprovalArgumentOnlyWhereNeeded() {
        try (Harness h = Harness.start()) {
            String sid = handshake(h.url(), h.token);
            Response list = listTools(h.url(), h.token, sid);
            Map<String, Object> echo = tool(list, "test_echo");
            Map<String, Object> echoProps = Json.asObject(Json.asObject(echo.get("inputSchema")).get("properties"));
            assertTrue(echoProps.containsKey("text"));
            assertFalse(echoProps.containsKey("confirmation_id"));
            Map<String, Object> write = tool(list, "test_write");
            Map<String, Object> writeProps = Json.asObject(Json.asObject(write.get("inputSchema")).get("properties"));
            assertTrue(writeProps.containsKey("confirmation_id"));
            assertTrue(Json.asString(write.get("description")).contains("approval"));
            assertEquals(Boolean.TRUE, Json.asObject(echo.get("annotations")).get("readOnlyHint"));
        }
    }

    @Test
    public void toolsRunOnTheGameThreadAndReturnRealResults() {
        try (Harness h = Harness.start()) {
            String sid = handshake(h.url(), h.token);
            Response echo = call(h.url(), h.token, sid, 3, "test_echo", Json.obj("text", "xin chào ✓"));
            assertEquals(200, echo.status());
            assertFalse(toolIsError(echo));
            assertTrue(toolText(echo).contains("xin chào ✓"));
            Map<String, Object> structured = Json.asObject(echo.result().get("structuredContent"));
            assertEquals("xin chào ✓", structured.get("echo"));
            Response thread = call(h.url(), h.token, sid, 4, "test_thread", Json.obj());
            Map<String, Object> t = Json.asObject(thread.result().get("structuredContent"));
            assertEquals(TestSupport.FakeMainThread.NAME, t.get("gameSide"));
            assertEquals("the HTTP worker thread must not be the game thread", Boolean.FALSE, t.get("callerIsGameThread"));
        }
    }

    @Test
    public void badArgumentsAreRejectedBeforeTheToolRuns() {
        try (Harness h = Harness.start()) {
            String sid = handshake(h.url(), h.token);
            Response missing = call(h.url(), h.token, sid, 3, "test_echo", Json.obj());
            assertTrue(toolIsError(missing));
            assertTrue(toolText(missing).startsWith("Invalid arguments"));
            Response extra = call(h.url(), h.token, sid, 4, "test_echo", Json.obj("text", "a", "extra", 1L));
            assertTrue(toolIsError(extra));
            Response range = call(h.url(), h.token, sid, 5, "test_slow", Json.obj("ms", 999999L, "text", "a"));
            assertTrue("out-of-range numbers are refused", toolIsError(range));
            Response type = call(h.url(), h.token, sid, 6, "test_echo", Json.obj("text", 5L));
            assertTrue(toolIsError(type));
        }
    }

    @Test
    public void unknownToolsMethodsAndMalformedMessagesGetProperErrors() {
        try (Harness h = Harness.start()) {
            String sid = handshake(h.url(), h.token);
            Response unknown = call(h.url(), h.token, sid, 3, "does_not_exist", Json.obj());
            assertTrue(unknown.json().get("error") != null || toolIsError(unknown));
            Response method = post(h.url(), h.token, rpc(4, "no/such/method", null), "Mcp-Session-Id", sid,
                    "MCP-Protocol-Version", PROTOCOL);
            assertEquals(-32601L, Json.asLong(method.error().get("code")).longValue());
            Response batch = post(h.url(), h.token, "[" + rpc(5, "ping", null) + "]", "Mcp-Session-Id", sid,
                    "MCP-Protocol-Version", PROTOCOL);
            assertTrue("batches are rejected", batch.status() >= 400 || batch.json().get("error") != null);
            Response badVersion = post(h.url(), h.token, rpc(6, "tools/list", null), "Mcp-Session-Id", sid,
                    "MCP-Protocol-Version", "1999-01-01");
            assertEquals(400, badVersion.status());
            Response ping = post(h.url(), h.token, rpc(7, "ping", null), "Mcp-Session-Id", sid,
                    "MCP-Protocol-Version", PROTOCOL);
            assertEquals(200, ping.status());
        }
    }

    @Test
    public void legacySseTransportWorksEndToEnd() throws Exception {
        try (Harness h = Harness.start(); SseClient sse = new SseClient(h.url(h.endpointId, "/sse"), h.token)) {
            SseEvent endpoint = sse.next(5);
            assertNotNull(endpoint);
            assertEquals("endpoint", endpoint.name());
            assertTrue(endpoint.data().startsWith("/mcp/" + h.endpointId + "/messages?sessionId="));
            String messages = h.base() + endpoint.data();

            Response accepted = post(messages, h.token, initializeBody());
            assertEquals(202, accepted.status());
            SseEvent init = sse.next(5);
            assertNotNull("the result arrives over the stream", init);
            assertEquals("message", init.name());
            assertEquals(PROTOCOL, Json.asObject(Json.asObject(Json.parse(init.data())).get("result"))
                    .get("protocolVersion"));
            assertEquals(202, post(messages, h.token, "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}")
                    .status());

            assertEquals(202, post(messages, h.token, rpc(2, "tools/list", null)).status());
            SseEvent list = sse.next(5);
            assertTrue(list.data().contains("test_echo"));

            assertEquals(202, post(messages, h.token, rpc(3, "tools/call",
                    Json.obj("name", "test_echo", "arguments", Json.obj("text", "via-sse")))).status());
            SseEvent callEvent = sse.next(5);
            assertTrue(callEvent.data().contains("via-sse"));

            assertEquals("the message endpoint needs credentials too", 401, post(messages, null,
                    rpc(4, "ping", null)).status());
            assertEquals(404, post(h.base() + "/mcp/" + h.endpointId + "/messages?sessionId=unknown-session-xyz",
                    h.token, rpc(4, "ping", null)).status());
        }
    }

    @Test
    public void modernStatelessEraWorksWithoutASession() throws Exception {
        try (Harness h = Harness.start()) {
            String version = "2026-07-28";
            Map<String, Object> meta = Json.obj("io.modelcontextprotocol/protocolVersion", version,
                    "io.modelcontextprotocol/clientCapabilities", Json.obj());
            Response discover = post(h.url(), h.token, rpc(1, "server/discover", Json.obj("_meta", meta)),
                    "MCP-Protocol-Version", version, "Mcp-Method", "server/discover");
            assertEquals(200, discover.status());
            assertTrue(Json.asArray(discover.result().get("supportedVersions")).contains(version));
            assertEquals("complete", discover.result().get("resultType"));

            Response list = post(h.url(), h.token, rpc(2, "tools/list", Json.obj("_meta", meta)),
                    "MCP-Protocol-Version", version, "Mcp-Method", "tools/list");
            assertEquals(200, list.status());
            assertTrue(names(list).contains("test_echo"));

            Response callRes = post(h.url(), h.token, rpc(3, "tools/call", Json.obj("name", "test_echo",
                    "arguments", Json.obj("text", "stateless"), "_meta", meta)),
                    "MCP-Protocol-Version", version, "Mcp-Method", "tools/call", "Mcp-Name", "test_echo");
            assertEquals(200, callRes.status());
            assertTrue(toolText(callRes).contains("stateless"));
            assertNull("the modern era creates no session", callRes.header("Mcp-Session-Id"));

            Response mismatch = post(h.url(), h.token, rpc(4, "tools/list", Json.obj("_meta", meta)),
                    "MCP-Protocol-Version", version, "Mcp-Method", "tools/call");
            assertEquals(400, mismatch.status());
            assertEquals(-32020L, Json.asLong(mismatch.error().get("code")).longValue());

            Map<String, Object> badMeta = Json.obj("io.modelcontextprotocol/protocolVersion", "2099-01-01",
                    "io.modelcontextprotocol/clientCapabilities", Json.obj());
            Response unsupported = post(h.url(), h.token, rpc(5, "tools/list", Json.obj("_meta", badMeta)),
                    "MCP-Protocol-Version", "2099-01-01", "Mcp-Method", "tools/list");
            assertEquals(400, unsupported.status());
            assertEquals(-32022L, Json.asLong(unsupported.error().get("code")).longValue());

            Response noMeta = post(h.url(), h.token, rpc(6, "tools/list", Json.obj("_meta", Json.obj())),
                    "MCP-Protocol-Version", version, "Mcp-Method", "tools/list");
            assertEquals(400, noMeta.status());
            assertEquals(-32602L, Json.asLong(noMeta.error().get("code")).longValue());
        }
    }
}
