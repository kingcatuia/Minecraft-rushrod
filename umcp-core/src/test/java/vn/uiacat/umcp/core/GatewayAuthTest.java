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
import static vn.uiacat.umcp.core.TestSupport.request;

import java.nio.file.Files;
import java.util.List;
import org.junit.Test;
import vn.uiacat.umcp.core.TestSupport.Harness;
import vn.uiacat.umcp.core.TestSupport.Response;
import vn.uiacat.umcp.core.json.Json;

/** Real HTTP requests against the real gateway: authentication, lockout, rate limits, Origin and body limits. */
public class GatewayAuthTest {
    private static final String WRONG_TOKEN = "umcp_" + "x".repeat(43);

    @Test
    public void firstRunCreatesCredentialsAndStoresOnlyHashes() throws Exception {
        try (Harness h = Harness.start()) {
            assertTrue(h.report.firstRun());
            assertNotNull(h.token);
            assertTrue(h.token.startsWith("umcp_"));
            assertTrue("token should be long", h.token.length() >= 40);
            assertNotNull(h.endpointId);
            String file = Files.readString(h.dir.resolve("credentials.json"));
            assertFalse("the token must not be stored in plain text", file.contains(h.token));
            assertTrue(file.contains("tokenHash"));
            String audit = Files.readString(h.dir.resolve("audit.log"));
            assertFalse("the audit log must not contain the token", audit.contains(h.token));
            // the one-time reveal is single use
            assertFalse(h.core.takeReveal().isPresent());
        }
    }

    @Test
    public void correctTokenAndEndpointAreAccepted() {
        try (Harness h = Harness.start()) {
            Response r = post(h.url(), h.token, initializeBody());
            assertEquals(200, r.status());
            assertNotNull(r.header("Mcp-Session-Id"));
            assertEquals(PROTOCOL, r.result().get("protocolVersion"));
            assertTrue(r.body().contains("universal-minecraft-mcp"));
            // a trailing slash is the same endpoint
            assertEquals(200, post(h.url() + "/", h.token, initializeBody()).status());
        }
    }

    @Test
    public void missingWrongTokenAndWrongEndpointAreRefused() {
        try (Harness h = Harness.start()) {
            Response none = post(h.url(), null, initializeBody());
            assertEquals(401, none.status());
            assertTrue(none.header("WWW-Authenticate").startsWith("Bearer"));
            Response wrong = post(h.url(), WRONG_TOKEN, initializeBody());
            assertEquals(401, wrong.status());
            assertFalse(wrong.body().contains(h.token));
            assertEquals(404, post(h.url("AAAAAAAAAAAAAAAAAAAAAAAA", ""), h.token, initializeBody()).status());
            assertEquals("the bare base path has no endpoint id", 404,
                    post(h.base() + "/mcp", h.token, initializeBody()).status());
            assertEquals(404, post(h.base() + "/elsewhere", h.token, initializeBody()).status());
            assertEquals(404, post(h.base() + "/mcp/%2e%2e/x", h.token, initializeBody()).status());
            Response basic = post(h.url(), null, initializeBody(), "Authorization", "Basic dXNlcjpwYXNz");
            assertEquals(401, basic.status());
            // nothing in a refusal reveals the real endpoint or token
            for (Response r : List.of(none, wrong, basic)) {
                assertFalse(r.body().contains(h.endpointId));
            }
        }
    }

    @Test
    public void bearerSchemeIsCaseInsensitiveButTheTokenIsNot() {
        try (Harness h = Harness.start()) {
            assertEquals(200, post(h.url(), null, initializeBody(), "Authorization", "bearer " + h.token).status());
            assertEquals(401, post(h.url(), null, initializeBody(), "Authorization",
                    "Bearer " + h.token.toUpperCase()).status());
            assertEquals(401, post(h.url(), null, initializeBody(), "Authorization",
                    "Bearer " + h.token + "x").status());
            assertEquals(401, post(h.url(), null, initializeBody(), "Authorization",
                    "Bearer " + "a".repeat(5000)).status());
        }
    }

    @Test
    public void repeatedWrongTokensLockTheAddressOutEvenForTheRightToken() {
        try (Harness h = Harness.start("security.failed-auth.max-failures", 3,
                "security.failed-auth.lockout-seconds", 60)) {
            for (int i = 0; i < 3; i++) {
                assertEquals(401, post(h.url(), WRONG_TOKEN + i, initializeBody()).status());
            }
            Response locked = post(h.url(), h.token, initializeBody());
            assertEquals(429, locked.status());
            assertNotNull(locked.header("Retry-After"));
            assertFalse("admins are alerted", h.alerts.isEmpty());
            assertFalse("alerts never contain credentials", h.alerts.get(0).contains(h.token));
            assertTrue(h.core.status().lockedClients() >= 1);
            assertTrue(h.core.metrics().lockouts.sum() >= 1);
        }
    }

    @Test
    public void guessingEndpointIdsIsCountedAndLocksTheGuesserOut() {
        try (Harness h = Harness.start("security.failed-auth.max-failures", 4)) {
            for (int i = 0; i < 4; i++) {
                assertEquals(404, post(h.url("guess" + i + "AAAAAAAAAAAAAAAAAAA", ""), h.token, initializeBody())
                        .status());
            }
            assertEquals(429, post(h.url(), h.token, initializeBody()).status());
        }
    }

    @Test
    public void requestsWithoutAnyCredentialDoNotCountAsGuesses() {
        try (Harness h = Harness.start("security.failed-auth.max-failures", 3)) {
            for (int i = 0; i < 10; i++) {
                assertEquals(401, post(h.url(), null, initializeBody()).status());
            }
            assertEquals(200, post(h.url(), h.token, initializeBody()).status());
        }
    }

    @Test
    public void lockoutFollowsTheForwardedClientOnlyBehindATrustedProxy() {
        try (Harness h = Harness.start("security.failed-auth.max-failures", 3,
                "server.trusted-proxies", List.of("127.0.0.1"))) {
            for (int i = 0; i < 3; i++) {
                post(h.url(), WRONG_TOKEN, initializeBody(), "X-Forwarded-For", "203.0.113.7");
            }
            assertEquals(429, post(h.url(), h.token, initializeBody(), "X-Forwarded-For", "203.0.113.7").status());
            assertEquals("another client behind the same proxy is unaffected", 200,
                    post(h.url(), h.token, initializeBody(), "X-Forwarded-For", "203.0.113.8").status());
        }
    }

    @Test
    public void aForgedForwardedForHeaderIsIgnoredWithoutATrustedProxy() {
        try (Harness h = Harness.start("security.failed-auth.max-failures", 3)) {
            for (int i = 0; i < 3; i++) {
                post(h.url(), WRONG_TOKEN, initializeBody(), "X-Forwarded-For", "198.51.100." + i);
            }
            assertEquals("lockout applies to the real peer", 429,
                    post(h.url(), h.token, initializeBody(), "X-Forwarded-For", "198.51.100.99").status());
        }
    }

    @Test
    public void perAddressRateLimitThrottlesFloods() {
        try (Harness h = Harness.start("security.rate-limit.per-ip-per-minute", 60,
                "security.rate-limit.per-ip-burst", 5)) {
            int ok = 0;
            int limited = 0;
            for (int i = 0; i < 25; i++) {
                int status = post(h.url(), null, initializeBody()).status();
                if (status == 429) {
                    limited++;
                } else {
                    assertEquals(401, status);
                    ok++;
                }
            }
            assertTrue("some requests pass before the bucket is empty", ok >= 5);
            assertTrue("a flood is throttled", limited >= 10);
            assertTrue(h.core.metrics().rateLimited.sum() >= 10);
        }
    }

    @Test
    public void browserOriginsAreRejectedUnlessAllowed() {
        try (Harness h = Harness.start()) {
            assertEquals(403, post(h.url(), h.token, initializeBody(), "Origin", "https://evil.example").status());
            assertTrue(h.core.metrics().rejectedOrigins.sum() >= 1);
        }
        try (Harness h = Harness.start("security.allowed-origins", List.of("https://app.example"))) {
            Response ok = post(h.url(), h.token, initializeBody(), "Origin", "https://app.example");
            assertEquals(200, ok.status());
            assertEquals("https://app.example", ok.header("Access-Control-Allow-Origin"));
            assertEquals(403, post(h.url(), h.token, initializeBody(), "Origin", "https://evil.example").status());
            Response preflight = request("OPTIONS", h.url(), null, "Origin", "https://app.example",
                    "Access-Control-Request-Method", "POST");
            assertEquals(204, preflight.status());
            assertTrue(preflight.header("Access-Control-Allow-Headers").contains("Authorization"));
            assertEquals(403, request("OPTIONS", h.url(), null, "Origin", "https://evil.example").status());
        }
    }

    @Test
    public void oversizedAndMistypedBodiesAreRefused() {
        try (Harness h = Harness.start("security.max-body-bytes", 2048)) {
            String big = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"ping\",\"pad\":\"" + "a".repeat(4000) + "\"}";
            assertEquals(413, post(h.url(), h.token, big).status());
            assertEquals(415, post(h.url(), h.token, initializeBody(), "Content-Type", "text/plain").status());
            Response notJson = post(h.url(), h.token, "{not json");
            assertEquals(400, notJson.status());
            assertEquals(-32700L, Json.asLong(notJson.error().get("code")).longValue());
            // the server is still fine afterwards
            assertEquals(200, post(h.url(), h.token, initializeBody()).status());
        }
    }

    @Test
    public void methodsAndSessionTermination() {
        try (Harness h = Harness.start()) {
            Response get = request("GET", h.url(), h.token);
            assertEquals(405, get.status());
            assertTrue(get.header("Allow").contains("POST"));
            assertEquals("authentication comes before method handling", 401, request("GET", h.url(), null).status());
            assertEquals(400, request("DELETE", h.url(), h.token).status());
            assertEquals(404, request("DELETE", h.url(), h.token, "Mcp-Session-Id", "nope-nope-nope").status());
            String sid = handshake(h.url(), h.token);
            assertEquals(200, listTools(h.url(), h.token, sid).status());
            assertEquals(204, request("DELETE", h.url(), h.token, "Mcp-Session-Id", sid).status());
            Response after = listTools(h.url(), h.token, sid);
            assertEquals(404, after.status());
            assertEquals(-32001L, Json.asLong(after.error().get("code")).longValue());
        }
    }

    @Test
    public void legacySseEndpointsCanBeSwitchedOff() {
        try (Harness h = Harness.start("transport.legacy-sse", false)) {
            assertEquals(404, request("GET", h.url(h.endpointId, "/sse"), h.token).status());
            assertEquals(404, post(h.url(h.endpointId, "/messages?sessionId=abcdefgh"), h.token, "{}").status());
            assertEquals(200, post(h.url(), h.token, initializeBody()).status());
        }
    }

    @Test
    public void sessionsAreRequiredAfterInitialize() {
        try (Harness h = Harness.start()) {
            Response noSession = post(h.url(), h.token, TestSupport.rpc(5, "tools/list", null));
            assertEquals(400, noSession.status());
            Response unknown = listTools(h.url(), h.token, "does-not-exist-session-id");
            assertEquals(404, unknown.status());
            String sid = handshake(h.url(), h.token);
            Response echo = call(h.url(), h.token, sid, 7, "test_echo", Json.obj("text", "hello"));
            assertEquals(200, echo.status());
            assertNull(echo.json().get("error"));
        }
    }
}
