package vn.uiacat.umcp.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static vn.uiacat.umcp.core.TestSupport.handshake;
import static vn.uiacat.umcp.core.TestSupport.initializeBody;
import static vn.uiacat.umcp.core.TestSupport.listTools;
import static vn.uiacat.umcp.core.TestSupport.post;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.time.Clock;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.Test;
import vn.uiacat.umcp.core.TestSupport.Harness;
import vn.uiacat.umcp.core.auth.CredentialService;
import vn.uiacat.umcp.core.auth.IssuedCredentials;
import vn.uiacat.umcp.core.auth.RotateScope;
import vn.uiacat.umcp.core.config.ConfigSource;
import vn.uiacat.umcp.core.config.UmcpSettings;
import vn.uiacat.umcp.core.spi.AdminNotifier;

/** Server restarts, saved configuration, the export file and start-up failures. */
public class PersistenceTest {

    @Test
    public void restartKeepsTheTokenAndEndpointButNotTheSessions() throws Exception {
        try (Harness h = Harness.start()) {
            String token = h.token;
            String endpoint = h.endpointId;
            String sid = handshake(h.url(), token);
            long generation = h.core.credentials().generation();

            h.restart();

            assertFalse("not a first run any more", h.report.firstRun());
            assertEquals(endpoint, h.endpointId);
            assertEquals(generation, h.core.credentials().generation());
            assertEquals("the token still works after a restart (only its hash was saved)", 200,
                    post(h.url(), token, initializeBody()).status());
            assertEquals("sessions do not survive a restart: clients must initialize again", 404,
                    listTools(h.url(), token, sid).status());
            assertFalse("the one-time reveal is not offered again", h.core.takeReveal().isPresent());
        }
    }

    @Test
    public void regeneratedCredentialsArePersistedAcrossRestarts() throws Exception {
        try (Harness h = Harness.start("security.failed-auth.max-failures", 100)) {
            String oldToken = h.token;
            IssuedCredentials issued = h.core.regenerate(RotateScope.ALL, "test", false);
            h.restart();
            assertEquals(issued.endpointId(), h.endpointId);
            assertEquals(200, post(h.url(), issued.token(), initializeBody()).status());
            assertEquals(401, post(h.url(), oldToken, initializeBody()).status());
        }
    }

    @Test
    public void aCorruptCredentialsFileIsMovedAsideAndFreshOnesAreIssued() throws Exception {
        try (Harness h = Harness.start("security.failed-auth.max-failures", 100)) {
            String oldToken = h.token;
            String oldUrl = h.url();
            h.core.stop();
            Files.writeString(h.dir.resolve("credentials.json"), "{{{ this is not json");
            h.boot(false);
            assertTrue(h.report.warnings().stream().anyMatch(w -> w.contains("unreadable")));
            try (Stream<Path> files = Files.list(h.dir)) {
                List<String> names = files.map(p -> p.getFileName().toString()).collect(Collectors.toList());
                assertTrue(names.toString(), names.stream().anyMatch(n -> n.startsWith("credentials.json.corrupt")));
            }
            assertNotEquals("new credentials were issued", oldUrl, h.url());
            assertEquals(404, post(oldUrl, oldToken, initializeBody()).status());
            Optional<CredentialService.Reveal> reveal = h.core.takeReveal();
            assertTrue(reveal.isPresent());
            assertEquals(200, post(h.base() + "/mcp/" + reveal.get().endpointId(), reveal.get().token(),
                    initializeBody()).status());
        }
    }

    @Test
    public void credentialFilesArePrivateOnPosixFileSystems() throws Exception {
        try (Harness h = Harness.start()) {
            Path file = h.dir.resolve("credentials.json");
            try {
                Set<PosixFilePermission> perms = Files.getPosixFilePermissions(file);
                assertEquals("only the owner may read the credentials file", Set.of(PosixFilePermission.OWNER_READ,
                        PosixFilePermission.OWNER_WRITE), perms);
            } catch (UnsupportedOperationException e) {
                // not a POSIX file system: nothing to check
            }
        }
    }

    @Test
    public void exportFileHoldsTheTokenBrieflyAndPrivately() throws Exception {
        try (Harness h = Harness.start()) {
            IssuedCredentials issued = h.core.regenerate(RotateScope.ALL, "console", true);
            Path file = h.core.exportConnectionInfo("console");
            String content = Files.readString(file);
            assertTrue(content.contains(issued.token()));
            assertTrue(content.contains(issued.endpointId()));
            try {
                assertEquals(Set.of(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE),
                        Files.getPosixFilePermissions(file));
            } catch (UnsupportedOperationException ignored) {
                // not POSIX
            }
            try {
                h.core.exportConnectionInfo("console");
                fail("the secret can be exported only once");
            } catch (UmcpCore.ExportException e) {
                assertTrue(e.getMessage(), e.getMessage().contains("no new token"));
            }
            h.core.regenerate(RotateScope.TOKEN, "console", false);
            assertFalse("changing credentials deletes the file", Files.exists(file));

            h.core.regenerate(RotateScope.TOKEN, "console", true);
            Path again = h.core.exportConnectionInfo("console");
            assertTrue(Files.exists(again));
            h.core.stop();
            assertFalse("stopping deletes the file", Files.exists(again));
        }
    }

    @Test
    public void exportCanBeDisabled() throws Exception {
        try (Harness h = Harness.start("auth.allow-export-file", false)) {
            h.core.regenerate(RotateScope.TOKEN, "console", true);
            try {
                h.core.exportConnectionInfo("console");
                fail("export is disabled");
            } catch (UmcpCore.ExportException e) {
                assertTrue(e.getMessage().contains("disabled"));
            }
            assertFalse(Files.exists(h.dir.resolve("connection-info.txt")));
        }
    }

    @Test
    public void statusAndUrlsShownOnTheConsoleNeverContainSecrets() throws Exception {
        try (Harness h = Harness.start()) {
            UmcpCore.StatusSnapshot st = h.core.status();
            String shown = st + " " + h.core.maskedEndpointUrl() + " " + h.core.listening();
            assertFalse(shown.contains(h.token));
            assertFalse(shown.contains(h.endpointId));
            assertTrue(h.core.endpointUrl().contains(h.endpointId));
            assertEquals(UmcpCore.State.RUNNING, st.state());
            assertTrue(st.tokenActive());
            assertNotNull(st.tokenHint());
            assertFalse("the hint reveals too little to be useful", st.tokenHint().contains(h.token.substring(8)));
        }
    }

    @Test
    public void unsafeConfigurationRefusesToStart() throws Exception {
        Path dir = Files.createTempDirectory("umcp-test-");
        try (TestSupport.FakeMainThread main = new TestSupport.FakeMainThread()) {
            UmcpSettings unsafe = UmcpSettings.parse(ConfigSource.ofMap(TestSupport.cfg("server.host", "0.0.0.0",
                    "server.port", TestSupport.freePort())), n -> null);
            UmcpCore core = new UmcpCore(dir, UmcpLogger.silent(), main, AdminNotifier.none(), "test", Clock.systemUTC());
            UmcpCore.StartReport report = core.start(unsafe);
            assertFalse("a public plain-HTTP bind needs an explicit opt-in", report.ok());
            assertEquals(UmcpCore.State.FAILED, core.state());
            assertTrue(report.errors().toString(), report.errors().get(0).contains("TLS"));
            assertFalse("nothing is listening", Files.exists(dir.resolve("connection-info.txt")));

            UmcpSettings optIn = UmcpSettings.parse(ConfigSource.ofMap(TestSupport.cfg("server.host", "127.0.0.1",
                    "server.port", TestSupport.freePort(), "auth.mode", "endpoint-secret", "auth.endpoint-mode",
                    "fixed")), n -> null);
            assertFalse("endpoint-secret needs a dynamic endpoint", optIn.fatalProblems().isEmpty());
        } finally {
            TestSupport.deleteTree(dir);
        }
    }

    @Test
    public void aPortThatIsInUseIsReportedNotThrown() throws Exception {
        try (Harness first = Harness.start()) {
            Path dir = Files.createTempDirectory("umcp-test-");
            try (TestSupport.FakeMainThread main = new TestSupport.FakeMainThread()) {
                UmcpSettings s = UmcpSettings.parse(ConfigSource.ofMap(TestSupport.cfg("server.host", "127.0.0.1",
                        "server.port", first.port)), n -> null);
                UmcpCore second = new UmcpCore(dir, UmcpLogger.silent(), main, AdminNotifier.none(), "test",
                        Clock.systemUTC());
                UmcpCore.StartReport report = second.start(s);
                assertFalse(report.ok());
                assertTrue(report.errors().toString(), report.errors().get(0).contains("already in use"));
                second.stop();
            } finally {
                TestSupport.deleteTree(dir);
            }
            assertEquals("the first server is unaffected", 200, post(first.url(), first.token, initializeBody()).status());
        }
    }

    @Test
    public void theSelfTestRunsRealChecksAndPassesOnAHealthyServer() throws Exception {
        try (Harness h = Harness.start()) {
            List<SelfTest.Check> checks = h.core.selfTest();
            for (SelfTest.Check c : checks) {
                assertNotEquals(c.id() + ": " + c.detail(), SelfTest.Level.FAIL, c.level());
            }
            for (String id : List.of("config", "credentials", "listener", "http-probe", "mcp-initialize",
                    "mcp-tools-list", "tools", "main-thread")) {
                assertTrue("missing check " + id, checks.stream().anyMatch(c -> c.id().equals(id)
                        && c.level() == SelfTest.Level.PASS));
            }
            assertEquals("the self-test must not leave sessions behind", 0, h.core.sessions().count());
            assertEquals("and must not count as an authentication failure", 0L, h.core.metrics().authFailures.sum());
        }
    }
}
