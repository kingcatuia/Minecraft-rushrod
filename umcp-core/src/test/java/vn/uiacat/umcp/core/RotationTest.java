package vn.uiacat.umcp.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static vn.uiacat.umcp.core.TestSupport.call;
import static vn.uiacat.umcp.core.TestSupport.handshake;
import static vn.uiacat.umcp.core.TestSupport.initializeBody;
import static vn.uiacat.umcp.core.TestSupport.listTools;
import static vn.uiacat.umcp.core.TestSupport.post;

import java.nio.file.Files;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.Test;
import vn.uiacat.umcp.core.TestSupport.Harness;
import vn.uiacat.umcp.core.TestSupport.Response;
import vn.uiacat.umcp.core.TestSupport.SseClient;
import vn.uiacat.umcp.core.TestSupport.SseEvent;
import vn.uiacat.umcp.core.auth.CredentialException;
import vn.uiacat.umcp.core.auth.IssuedCredentials;
import vn.uiacat.umcp.core.auth.RotateScope;
import vn.uiacat.umcp.core.auth.Secrets;
import vn.uiacat.umcp.core.json.Json;

/**
 * The spec's most important requirement: regenerate/revoke really invalidates the old credentials - the token,
 * the endpoint, sessions that were already authenticated, and open event streams - and not just a display string.
 */
public class RotationTest {
    private static final Object[] NO_LOCKOUT = {"security.failed-auth.max-failures", 100};

    @Test
    public void regenerateAllKillsOldTokenEndpointSessionsAndStreams() throws Exception {
        try (Harness h = Harness.start(NO_LOCKOUT)) {
            String oldToken = h.token;
            String oldEndpoint = h.endpointId;
            String oldUrl = h.url();
            String sid = handshake(oldUrl, oldToken);
            assertEquals(200, listTools(oldUrl, oldToken, sid).status());
            try (SseClient sse = new SseClient(h.url(oldEndpoint, "/sse"), oldToken)) {
                SseEvent first = sse.next(5);
                assertNotNull("the event stream announces its message endpoint", first);
                assertEquals("endpoint", first.name());
                long before = h.core.credentials().generation();

                IssuedCredentials issued = h.core.regenerate(RotateScope.ALL, "test", false);

                assertTrue(issued.tokenChanged());
                assertTrue(issued.endpointChanged());
                assertNotEquals(oldToken, issued.token());
                assertNotEquals(oldEndpoint, issued.endpointId());
                assertTrue(issued.generation() > before);
                String newUrl = h.url(issued.endpointId(), "");

                assertEquals("old token on the old endpoint", 404, post(oldUrl, oldToken, initializeBody()).status());
                assertEquals("old token on the new endpoint", 401, post(newUrl, oldToken, initializeBody()).status());
                assertEquals("new token on the old endpoint", 404,
                        post(oldUrl, issued.token(), initializeBody()).status());
                Response staleWithNew = listTools(newUrl, issued.token(), sid);
                assertEquals("a session opened before the rotation cannot be reused even with the new credentials",
                        404, staleWithNew.status());
                assertEquals(-32001L, Json.asLong(staleWithNew.error().get("code")).longValue());
                assertEquals(404, listTools(oldUrl, oldToken, sid).status());
                sse.ended.get(5, TimeUnit.SECONDS); // the open event stream was cut

                String sid2 = handshake(newUrl, issued.token());
                assertEquals(200, call(newUrl, issued.token(), sid2, 9, "test_echo", Json.obj("text", "x")).status());

                String file = Files.readString(h.dir.resolve("credentials.json"));
                assertFalse(file.contains(oldToken));
                assertFalse(file.contains(issued.token()));
                assertFalse(file.contains(oldEndpoint));
                assertTrue(file.contains(issued.endpointId()));
                assertTrue(h.core.metrics().sessionsCut.sum() >= 2);
                assertEquals(1, new HashSet<>(java.util.List.of(issued.generation())).size());
            }
        }
    }

    @Test
    public void regenerateTokenKeepsTheEndpointButKillsTheOldToken() throws Exception {
        try (Harness h = Harness.start(NO_LOCKOUT)) {
            String oldToken = h.token;
            String sid = handshake(h.url(), oldToken);
            IssuedCredentials issued = h.core.regenerate(RotateScope.TOKEN, "test", false);
            assertTrue(issued.tokenChanged());
            assertFalse(issued.endpointChanged());
            assertEquals(h.endpointId, h.core.credentials().current().endpointId());
            assertEquals(401, post(h.url(), oldToken, initializeBody()).status());
            assertEquals(404, listTools(h.url(), issued.token(), sid).status());
            assertEquals(200, post(h.url(), issued.token(), initializeBody()).status());
        }
    }

    @Test
    public void regenerateEndpointMovesTheUrlButKeepsTheToken() throws Exception {
        try (Harness h = Harness.start(NO_LOCKOUT)) {
            String sid = handshake(h.url(), h.token);
            IssuedCredentials issued = h.core.regenerate(RotateScope.ENDPOINT, "test", false);
            assertFalse(issued.tokenChanged());
            assertNull(issued.token());
            assertTrue(issued.endpointChanged());
            assertEquals(404, post(h.url(), h.token, initializeBody()).status());
            assertEquals(404, listTools(h.url(issued.endpointId(), ""), h.token, sid).status());
            assertEquals(200, post(h.url(issued.endpointId(), ""), h.token, initializeBody()).status());
        }
    }

    @Test
    public void revokeRefusesEverythingUntilNewCredentialsAreCreated() throws Exception {
        try (Harness h = Harness.start(NO_LOCKOUT)) {
            String sid = handshake(h.url(), h.token);
            h.core.revoke(RotateScope.TOKEN, "test");
            assertEquals(401, post(h.url(), h.token, initializeBody()).status());
            assertEquals("the old session is useless without a valid token", 401,
                    listTools(h.url(), h.token, sid).status());
            assertFalse(h.core.status().tokenActive());
            boolean failed = h.core.selfTest().stream().anyMatch(c -> c.id().equals("credentials")
                    && c.level() == SelfTest.Level.FAIL);
            assertTrue("the self-test reports the revoked token", failed);
            IssuedCredentials issued = h.core.regenerate(RotateScope.TOKEN, "test", false);
            assertEquals(200, post(h.url(), issued.token(), initializeBody()).status());
            assertEquals(401, post(h.url(), h.token, initializeBody()).status());
        }
    }

    @Test
    public void aRevokedTokenStaysRevokedAfterARestart() throws Exception {
        try (Harness h = Harness.start(NO_LOCKOUT)) {
            String oldToken = h.token;
            String endpoint = h.endpointId;
            h.core.revoke(RotateScope.TOKEN, "test");
            h.restart();
            assertFalse(h.core.status().tokenActive());
            assertEquals(endpoint, h.endpointId);
            assertEquals("the revoked token must not work after a restart", 401,
                    post(h.url(), oldToken, initializeBody()).status());
        }
    }

    @Test
    public void aRevokedEndpointStaysGoneAfterARestart() throws Exception {
        try (Harness h = Harness.start(NO_LOCKOUT)) {
            String oldToken = h.token;
            String oldUrl = h.url();
            h.core.revoke(RotateScope.ALL, "test");
            h.restart();
            assertFalse(h.core.status().tokenActive());
            assertFalse(h.core.status().endpointActive());
            assertEquals(404, post(oldUrl, oldToken, initializeBody()).status());
            assertEquals(404, post(h.base() + "/mcp", oldToken, initializeBody()).status());
            IssuedCredentials issued = h.core.regenerate(RotateScope.ALL, "test", false);
            assertEquals(200, post(h.url(issued.endpointId(), ""), issued.token(), initializeBody()).status());
        }
    }

    @Test
    public void aRequestThatStartedUnderOldCredentialsIsDiscarded() throws Exception {
        try (Harness h = Harness.start(NO_LOCKOUT)) {
            String sid = handshake(h.url(), h.token);
            CompletableFuture<Response> slow = CompletableFuture.supplyAsync(() -> call(h.url(), h.token, sid, 3,
                    "test_slow", Json.obj("ms", 1200L, "text", "secret-result")));
            Thread.sleep(300);
            h.core.regenerate(RotateScope.TOKEN, "test", false);
            Response r = slow.get(10, TimeUnit.SECONDS);
            assertEquals("the result computed for the old credentials is not delivered", 401, r.status());
            assertFalse(r.body().contains("secret-result"));
        }
    }

    @Test
    public void aFailedWriteLeavesTheOldCredentialsActive() throws Exception {
        java.util.concurrent.atomic.AtomicBoolean failWrites = new java.util.concurrent.atomic.AtomicBoolean();
        java.util.concurrent.atomic.AtomicReference<vn.uiacat.umcp.core.auth.CredentialSet> saved =
                new java.util.concurrent.atomic.AtomicReference<>();
        vn.uiacat.umcp.core.auth.CredentialStore store = new vn.uiacat.umcp.core.auth.CredentialStore() {
            @Override
            public java.util.Optional<vn.uiacat.umcp.core.auth.CredentialSet> load() {
                return java.util.Optional.ofNullable(saved.get());
            }

            @Override
            public void save(vn.uiacat.umcp.core.auth.CredentialSet set) throws java.io.IOException {
                if (failWrites.get()) {
                    throw new java.io.IOException("disk full");
                }
                saved.set(set);
            }
        };
        vn.uiacat.umcp.core.auth.CredentialService service = new vn.uiacat.umcp.core.auth.CredentialService(store,
                java.time.Clock.systemUTC(), UmcpLogger.silent(), vn.uiacat.umcp.core.security.AuditLog.none(),
                vn.uiacat.umcp.core.auth.EndpointMode.DYNAMIC);
        assertTrue(service.initialize(vn.uiacat.umcp.core.auth.EndpointMode.DYNAMIC).ok());
        String oldToken = service.takeReveal().orElseThrow().token();
        long generation = service.generation();
        failWrites.set(true);
        try {
            service.regenerate(RotateScope.ALL, "test");
            fail("regenerate must report the failed write");
        } catch (CredentialException e) {
            assertEquals(CredentialException.Code.PERSIST_FAILED, e.code());
        }
        assertEquals("nothing changed in memory either", generation, service.generation());
        assertTrue("the old token still works", service.authenticate(
                vn.uiacat.umcp.core.auth.AuthMode.BEARER, service.current().endpointId(), oldToken).ok());
    }

    @Test
    public void tokensAndEndpointIdsAreRandomAndLong() {
        Set<String> tokens = new HashSet<>();
        Set<String> endpoints = new HashSet<>();
        for (int i = 0; i < 500; i++) {
            String t = Secrets.newToken();
            assertTrue(t.startsWith("umcp_"));
            assertTrue(t.length() >= 48);
            assertTrue(t.matches("umcp_[A-Za-z0-9_-]+"));
            tokens.add(t);
            endpoints.add(Secrets.newEndpointId());
        }
        assertEquals(500, tokens.size());
        assertEquals(500, endpoints.size());
    }

    @Test
    public void fixedEndpointCannotBeRegeneratedButTokenCan() throws Exception {
        try (Harness h = Harness.start("auth.endpoint-mode", "fixed")) {
            assertNull(h.endpointId);
            assertEquals(200, post(h.base() + "/mcp", h.token, initializeBody()).status());
            assertEquals("a fixed endpoint has no id segment", 404,
                    post(h.base() + "/mcp/abcdefgh", h.token, initializeBody()).status());
            try {
                h.core.regenerate(RotateScope.ENDPOINT, "test", false);
                fail("a fixed endpoint cannot be regenerated");
            } catch (CredentialException e) {
                assertEquals(CredentialException.Code.ENDPOINT_IS_FIXED, e.code());
            }
            String oldToken = h.token;
            IssuedCredentials issued = h.core.regenerate(RotateScope.TOKEN, "test", false);
            assertEquals(401, post(h.base() + "/mcp", oldToken, initializeBody()).status());
            assertEquals(200, post(h.base() + "/mcp", issued.token(), initializeBody()).status());
        }
    }

    @Test
    public void endpointSecretModeNeedsOnlyTheUrlAndRotationMovesIt() throws Exception {
        try (Harness h = Harness.start("auth.mode", "endpoint-secret")) {
            assertEquals(200, post(h.url(), null, initializeBody()).status());
            assertEquals(404, post(h.base() + "/mcp", null, initializeBody()).status());
            assertEquals(404, post(h.url("AAAAAAAAAAAAAAAAAAAAAAAA", ""), null, initializeBody()).status());
            IssuedCredentials issued = h.core.regenerate(RotateScope.ENDPOINT, "test", false);
            assertEquals(404, post(h.url(), null, initializeBody()).status());
            assertEquals(200, post(h.url(issued.endpointId(), ""), null, initializeBody()).status());
        }
    }

    @Test
    public void bothModeNeedsTheTokenAndTheEndpoint() throws Exception {
        try (Harness h = Harness.start("auth.mode", "both")) {
            assertEquals(401, post(h.url(), null, initializeBody()).status());
            assertEquals(200, post(h.url(), h.token, initializeBody()).status());
            assertEquals(404, post(h.url("AAAAAAAAAAAAAAAAAAAAAAAA", ""), h.token, initializeBody()).status());
        }
    }
}
