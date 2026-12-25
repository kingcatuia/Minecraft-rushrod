package vn.uiacat.umcp.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static vn.uiacat.umcp.core.TestSupport.call;
import static vn.uiacat.umcp.core.TestSupport.handshake;
import static vn.uiacat.umcp.core.TestSupport.toolIsError;
import static vn.uiacat.umcp.core.TestSupport.toolText;

import java.nio.file.Files;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.Test;
import vn.uiacat.umcp.core.TestSupport.Harness;
import vn.uiacat.umcp.core.TestSupport.Response;
import vn.uiacat.umcp.core.auth.RotateScope;
import vn.uiacat.umcp.core.json.Json;
import vn.uiacat.umcp.core.mcp.PendingActionManager;
import vn.uiacat.umcp.core.mcp.Tool;
import vn.uiacat.umcp.core.mcp.ToolException;
import vn.uiacat.umcp.core.mcp.ToolResult;
import vn.uiacat.umcp.core.mcp.Tools;

/** The human-in-the-loop approval flow for high-impact tools. */
public class ApprovalTest {
    private static final Pattern ID = Pattern.compile("Approval id: ([A-Z0-9]{6})");

    private static String idFrom(Response r) {
        Matcher m = ID.matcher(toolText(r));
        assertTrue("an approval id is returned: " + toolText(r), m.find());
        return m.group(1);
    }

    private static Response write(Harness h, String sid, long id, String value, String confirmation) {
        Map<String, Object> args = Json.obj("value", value);
        if (confirmation != null) {
            args.put("confirmation_id", confirmation);
        }
        return call(h.url(), h.token, sid, id, "test_write", args);
    }

    @Test
    public void dangerousToolsNeedAnAdminAndEachApprovalWorksOnce() {
        try (Harness h = Harness.start()) {
            String sid = handshake(h.url(), h.token);
            Response first = write(h, sid, 10, "a", null);
            assertTrue(toolIsError(first));
            assertTrue(toolText(first).contains("NOT EXECUTED"));
            String id = idFrom(first);
            assertEquals("admins are notified once", 1, h.approvals.size());
            assertTrue(h.approvals.get(0).startsWith(id));

            Response early = write(h, sid, 11, "a", id);
            assertTrue(toolIsError(early));
            assertTrue("not executed before an admin decides", toolText(early).contains("has not approved"));

            assertNotNull(h.core.pending().approve(id, "Admin"));
            Response other = write(h, sid, 12, "DIFFERENT", id);
            assertTrue("an approval cannot be reused for other arguments", toolIsError(other));
            assertTrue(toolText(other).contains("different tool call"));

            Response ok = write(h, sid, 13, "a", id);
            assertFalse(toolIsError(ok));
            assertEquals("done:a", toolText(ok));

            Response again = write(h, sid, 14, "a", id);
            assertTrue("an approval works exactly once", toolIsError(again));
            assertTrue(toolText(again).contains("Unknown or expired"));
        }
    }

    @Test
    public void aDeniedRequestNeverRuns() {
        try (Harness h = Harness.start()) {
            String sid = handshake(h.url(), h.token);
            String id = idFrom(write(h, sid, 1, "x", null));
            assertNotNull(h.core.pending().deny(id, "Admin"));
            Response r = write(h, sid, 2, "x", id);
            assertTrue(toolIsError(r));
            assertTrue(toolText(r).contains("denied"));
        }
    }

    @Test
    public void repeatingTheSameRequestDoesNotSpamAdmins() {
        try (Harness h = Harness.start()) {
            String sid = handshake(h.url(), h.token);
            String a = idFrom(write(h, sid, 1, "same", null));
            String b = idFrom(write(h, sid, 2, "same", null));
            String c = idFrom(write(h, sid, 3, "same", null));
            assertEquals(a, b);
            assertEquals(a, c);
            assertEquals(1, h.approvals.size());
            String other = idFrom(write(h, sid, 4, "different", null));
            assertNotEquals(a, other);
            assertEquals(2, h.approvals.size());
        }
    }

    @Test
    public void approvalsDieWhenCredentialsChange() throws Exception {
        try (Harness h = Harness.start()) {
            String sid = handshake(h.url(), h.token);
            String id = idFrom(write(h, sid, 1, "x", null));
            assertNotNull(h.core.pending().approve(id, "Admin"));
            var issued = h.core.regenerate(RotateScope.TOKEN, "test", false);
            String sid2 = handshake(h.url(), issued.token());
            Response r = call(h.url(), issued.token(), sid2, 2, "test_write",
                    Json.obj("value", "x", "confirmation_id", id));
            assertTrue(toolIsError(r));
            assertTrue("the old approval is gone", toolText(r).contains("Unknown or expired"));
            assertTrue(h.core.pending().list().isEmpty());
        }
    }

    @Test
    public void theApprovalQueueIsBounded() {
        try (Harness h = Harness.start("security.confirmation.max-pending", 2)) {
            String sid = handshake(h.url(), h.token);
            idFrom(write(h, sid, 1, "one", null));
            idFrom(write(h, sid, 2, "two", null));
            Response third = write(h, sid, 3, "three", null);
            assertTrue(toolIsError(third));
            assertTrue(toolText(third).contains("Too many approvals"));
            assertEquals(2, h.approvals.size());
        }
    }

    @Test
    public void readToolsNeverAskForApproval() {
        try (Harness h = Harness.start()) {
            String sid = handshake(h.url(), h.token);
            Response r = call(h.url(), h.token, sid, 1, "test_echo", Json.obj("text", "hi"));
            assertFalse(toolIsError(r));
            assertTrue(h.approvals.isEmpty());
        }
    }

    @Test
    public void aGroupThatDoesNotNeedConfirmationRunsDirectly() {
        try (Harness h = Harness.start("tools.groups.world.require-confirmation", false)) {
            String sid = handshake(h.url(), h.token);
            Response r = write(h, sid, 1, "direct", null);
            assertFalse(toolIsError(r));
            assertEquals("done:direct", toolText(r));
        }
    }

    // ------------------------------------------------------------------ calls no approval could make succeed

    /** Needs approval. Refuses "forbidden" (and "later" once {@code strict}); its check crashes on "boom". */
    private static Tool picky(AtomicBoolean strict, AtomicInteger runs) {
        return Tools.define("test_picky").description("Test tool with a precheck.").group("world")
                .schema(Tools.schema().string("value", "value", true).build()).write(false, true)
                .precheck((ctx, args) -> {
                    Object v = args.get("value");
                    if ("boom".equals(v)) {
                        throw new IllegalStateException("precheck blew up");
                    }
                    if ("forbidden".equals(v) || (strict.get() && "later".equals(v))) {
                        throw new ToolException("'" + v + "' can never be run");
                    }
                })
                .handler((ctx, args) -> {
                    runs.incrementAndGet();
                    return ToolResult.text("done:" + args.get("value"));
                }).build();
    }

    private static Response pick(Harness h, String sid, long id, String value, String confirmation) {
        Map<String, Object> args = Json.obj("value", value);
        if (confirmation != null) {
            args.put("confirmation_id", confirmation);
        }
        return call(h.url(), h.token, sid, id, "test_picky", args);
    }

    @Test
    public void aCallThatCanNeverRunIsRefusedBeforeAnyoneIsAsked() throws Exception {
        AtomicInteger runs = new AtomicInteger();
        try (Harness h = Harness.start()) {
            h.core.tools().register(picky(new AtomicBoolean(), runs));
            String sid = handshake(h.url(), h.token);
            Response r = pick(h, sid, 1, "forbidden", null);
            assertTrue(toolIsError(r));
            assertEquals("'forbidden' can never be run", toolText(r));
            assertEquals("a made-up approval id changes nothing", "'forbidden' can never be run",
                    toolText(pick(h, sid, 2, "forbidden", "ABCDEF")));
            Response crash = pick(h, sid, 3, "boom", null);
            assertTrue(toolIsError(crash));
            assertTrue(toolText(crash), toolText(crash).contains("failed unexpectedly"));
            assertTrue("no admin is notified", h.approvals.isEmpty());
            assertTrue("nothing waits in /umcp pending", h.core.pending().list().isEmpty());
            assertEquals(0, runs.get());
            String audit = Files.readString(h.dir.resolve("audit.log"));
            assertTrue(audit, audit.contains("\"refused\""));
            assertFalse(audit, audit.contains("approval.requested"));
            // the same tool still asks for approval when the call could succeed
            idFrom(pick(h, sid, 4, "fine", null));
            assertEquals(1, h.approvals.size());
        }
    }

    @Test
    public void anApprovedCallThatHasSinceBecomeForbiddenDoesNotRun() {
        AtomicBoolean strict = new AtomicBoolean();
        AtomicInteger runs = new AtomicInteger();
        try (Harness h = Harness.start()) {
            h.core.tools().register(picky(strict, runs));
            String sid = handshake(h.url(), h.token);
            String id = idFrom(pick(h, sid, 1, "later", null));
            assertNotNull(h.core.pending().approve(id, "Admin"));
            strict.set(true);
            Response r = pick(h, sid, 2, "later", id);
            assertTrue(toolIsError(r));
            assertEquals("'later' can never be run", toolText(r));
            assertEquals(0, runs.get());
        }
    }

    // ------------------------------------------------------------------ the manager on its own

    private static final class MutableClock extends Clock {
        private Instant now;

        MutableClock(Instant start) {
            this.now = start;
        }

        void advance(Duration d) {
            now = now.plus(d);
        }

        @Override
        public ZoneId getZone() {
            return ZoneId.of("UTC");
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }

    @Test
    public void anApprovalExpires() {
        MutableClock clock = new MutableClock(Instant.parse("2026-01-01T00:00:00Z"));
        PendingActionManager m = new PendingActionManager(clock);
        m.configure(Duration.ofSeconds(60), 5);
        Map<String, Object> args = Json.obj("value", "x");
        var requested = m.request("test_write", "world", args, "x", "127.0.0.1", 7);
        String id = requested.pending().id();
        m.approve(id, "Admin");
        clock.advance(Duration.ofSeconds(61));
        assertEquals(PendingActionManager.ConsumeResult.EXPIRED,
                m.consume(id, "test_write", PendingActionManager.hashArguments(args), 7));
    }

    @Test
    public void anApprovalBelongsToTheCredentialGenerationItWasRequestedUnder() {
        PendingActionManager m = new PendingActionManager(Clock.systemUTC());
        Map<String, Object> args = Json.obj("value", "x");
        String id = m.request("t", "world", args, "x", "ip", 1).pending().id();
        m.approve(id, "Admin");
        assertEquals(PendingActionManager.ConsumeResult.UNKNOWN,
                m.consume(id, "t", PendingActionManager.hashArguments(args), 2));
    }
}
