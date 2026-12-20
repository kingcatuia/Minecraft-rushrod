package vn.uiacat.umcp.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static vn.uiacat.umcp.core.ChatTestSupport.call;
import static vn.uiacat.umcp.core.ChatTestSupport.text;

import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.Test;
import vn.uiacat.umcp.core.ChatTestSupport.ChatRig;
import vn.uiacat.umcp.core.ChatTestSupport.RecordingSink;
import vn.uiacat.umcp.core.chat.ChatFailure;
import vn.uiacat.umcp.core.chat.ChatService;
import vn.uiacat.umcp.core.chat.provider.AiProvider;
import vn.uiacat.umcp.core.chat.provider.AiProviderException;
import vn.uiacat.umcp.core.chat.provider.AiStep;
import vn.uiacat.umcp.core.chat.provider.AiToolCall;
import vn.uiacat.umcp.core.chat.provider.AiToolSpec;
import vn.uiacat.umcp.core.json.Json;
import vn.uiacat.umcp.core.mcp.McpEngine;
import vn.uiacat.umcp.core.mcp.ToolResult;
import vn.uiacat.umcp.core.mcp.Tools;

/**
 * The chat service against the REAL MCP engine, real tools and a stand-in main thread, with a scripted "AI".
 * Provider wire formats are tested separately in {@link ProviderWireTest}.
 */
public class ChatServiceTest {
    private static final String STEVE = "uuid-steve";
    private static final String ALEX = "uuid-alex";

    private static List<String> toolNames(AiProvider.Context c) {
        List<String> names = new ArrayList<>();
        for (AiToolSpec t : c.tools()) {
            names.add(t.name());
        }
        return names;
    }

    // ------------------------------------------------------------------------------------------ the basics

    @Test
    public void aPlainAnswerReachesThePlayerWithMarkdownRemovedAndBecomesHistory() {
        try (ChatRig rig = ChatRig.of()) {
            rig.provider.script = r -> text("Xin chào **Steve**!\n\n- một\n- hai\n\n`/home` nhé");
            RecordingSink sink = rig.ask(STEVE, "Steve", "chào bạn");
            assertTrue(sink.failures.toString(), sink.failures.isEmpty());
            assertEquals("Xin chào Steve!\n\n• một\n• hai\n\n/home nhé", sink.replyText());
            assertTrue(sink.events.get(0).startsWith("THINKING"));
            assertEquals(1, rig.chat.historyExchanges(STEVE));

            rig.provider.script = r -> text("Mình nhớ.");
            rig.ask(STEVE, "Steve", "bạn nhớ gì?");
            AiProvider.Context second = rig.provider.contexts.get(1);
            assertEquals(2, second.history().size());
            assertTrue(second.history().get(0).fromUser());
            assertEquals("chào bạn", second.history().get(0).text());
            assertFalse(second.history().get(1).fromUser());
            assertTrue(second.history().get(1).text().startsWith("Xin chào Steve!"));
            assertTrue(second.systemPrompt().contains("\"Steve\""));
        }
    }

    @Test
    public void toolCallsGoThroughTheRealEngineAndRunOnTheGameThread() {
        try (ChatRig rig = ChatRig.of()) {
            rig.provider.script = r -> r.index() == 0 ? call("c1", "test_thread")
                    : text("kết quả " + r.outputs().get(0).text());
            RecordingSink sink = rig.ask(STEVE, "Steve", "luồng nào chạy?");
            assertTrue(sink.failures.toString(), sink.failures.isEmpty());
            assertTrue(sink.replyText(), sink.replyText().contains("fake-main-thread"));
            assertTrue("the chat worker is not the game thread", sink.replyText().contains("false"));
            assertTrue(sink.events.toString(), sink.events.contains("TOOL:test_thread"));
            assertEquals(1, rig.h.core.metrics().toolCalls.sum());
        }
    }

    @Test
    public void toolResultsAreHandedBackWithTheCallId() {
        try (ChatRig rig = ChatRig.of()) {
            rig.provider.script = r -> r.index() == 0 ? call("call-42", "test_echo", "text", "ping")
                    : text("ok");
            rig.ask(STEVE, "Steve", "echo");
            ChatTestSupport.ScriptedProvider.Round second = rig.provider.rounds.get(1);
            assertEquals(1, second.outputs().size());
            assertEquals("call-42", second.outputs().get(0).callId());
            assertEquals("test_echo", second.outputs().get(0).name());
            assertFalse(second.outputs().get(0).error());
            assertTrue(second.outputs().get(0).text().contains("ping"));
        }
    }

    // ------------------------------------------------------------------------------------------ which tools

    @Test
    public void theToolListIsTheLiveRegistryNarrowedByWhatThePlayerMayUse() {
        try (ChatRig rig = ChatRig.of()) {
            rig.ask(STEVE, "Steve", "hi");
            List<String> all = toolNames(rig.provider.contexts.get(0));
            assertTrue(all.toString(), all.containsAll(List.of("test_echo", "test_thread", "test_slow", "test_write")));

            RecordingSink limited = new RecordingSink();
            assertTrue(rig.chat.submit(new ChatService.Request(ALEX, "Alex", "hi", limited,
                    group -> group.equals("read"))).accepted());
            assertTrue(limited.await(10_000));
            List<String> readOnly = toolNames(rig.provider.contexts.get(1));
            assertTrue(readOnly.contains("test_echo"));
            assertFalse("a group the player has no permission for is not offered", readOnly.contains("test_write"));

            rig.h.core.tools().register(Tools.define("test_added_later").description("added while running")
                    .group("read").readOnly().handler((ctx, args) -> ToolResult.text("late")).build());
            rig.ask(STEVE, "Steve", "again");
            assertTrue(toolNames(rig.provider.contexts.get(2)).contains("test_added_later"));
            assertTrue(rig.h.core.tools().unregister("test_added_later"));
            rig.ask(STEVE, "Steve", "and again");
            assertFalse(toolNames(rig.provider.contexts.get(3)).contains("test_added_later"));
        }
    }

    @Test
    public void groupsDisabledOnTheServerAreNeverOfferedAndNeverRunEvenIfTheModelAsks() {
        try (ChatRig rig = ChatRig.with(new Object[] {"tools.groups.world.enabled", false})) {
            rig.provider.script = r -> r.index() == 0 ? call("w", "test_write", "value", "x") : text("done");
            rig.ask(STEVE, "Steve", "write");
            assertFalse(toolNames(rig.provider.contexts.get(0)).contains("test_write"));
            ChatTestSupport.ScriptedProvider.Round second = rig.provider.rounds.get(1);
            assertTrue(second.outputs().get(0).error());
            assertTrue(second.outputs().get(0).text().startsWith("Unknown tool"));
        }
    }

    @Test
    public void theConsoleGroupIsNeverAvailableFromChatWhateverTheConfigSays() {
        try (ChatRig rig = ChatRig.with(new Object[] {"tools.groups.console.enabled", true},
                "chat.allowed-groups", List.of("read", "console"))) {
            rig.h.core.tools().register(Tools.define("test_console").description("console tool").group("console")
                    .handler((ctx, args) -> ToolResult.text("ran")).build());
            assertTrue(rig.warnings.toString(), rig.warnings.stream().anyMatch(w -> w.contains("console")));
            rig.provider.script = r -> r.index() == 0 ? call("k", "test_console") : text("done");
            rig.ask(STEVE, "Steve", "run it");
            assertFalse(toolNames(rig.provider.contexts.get(0)).contains("test_console"));
            assertTrue(rig.provider.rounds.get(1).outputs().get(0).error());
            // and it is a real refusal, not a hidden execution: the engine never ran the tool
            assertEquals(0, rig.h.core.metrics().toolCalls.sum());
        }
    }

    @Test
    public void toolNamesThatProvidersRejectGetAnAliasAndMapBack() {
        try (ChatRig rig = ChatRig.of()) {
            rig.h.core.tools().register(Tools.define("ext.list-things").description("dotted name").group("read")
                    .readOnly().handler((ctx, args) -> ToolResult.text("listed")).build());
            rig.provider.script = r -> {
                if (r.index() == 0) {
                    String alias = r.context().tools().stream().map(AiToolSpec::name)
                            .filter(n -> n.startsWith("ext")).findFirst().orElse("missing");
                    return call("a1", alias);
                }
                return text(r.outputs().get(0).text());
            };
            RecordingSink sink = rig.ask(STEVE, "Steve", "list");
            List<String> names = toolNames(rig.provider.contexts.get(0));
            assertFalse(names.toString(), names.contains("ext.list-things"));
            assertTrue(names.toString(), names.contains("ext_list-things"));
            assertEquals("listed", sink.replyText());
        }
    }

    @Test
    public void unknownToolsAndBadArgumentsAreReportedBackToTheModelNotExecuted() {
        try (ChatRig rig = ChatRig.of()) {
            rig.provider.script = r -> {
                if (r.index() == 0) {
                    return new AiStep("", List.of(new AiToolCall("a", "does_not_exist", Json.obj()),
                            new AiToolCall("b", "test_slow", Json.obj("ms", 5L)),
                            new AiToolCall("c", "test_echo", Json.obj(), "The tool arguments were not valid.")),
                            AiStep.Finish.TOOL_CALLS);
                }
                return text("ok");
            };
            rig.ask(STEVE, "Steve", "break things");
            var outputs = rig.provider.rounds.get(1).outputs();
            assertEquals(3, outputs.size());
            assertTrue(outputs.get(0).error() && outputs.get(0).text().startsWith("Unknown tool"));
            assertTrue(outputs.get(1).error() && outputs.get(1).text().startsWith("Invalid arguments"));
            assertTrue(outputs.get(2).error() && outputs.get(2).text().contains("not valid"));
        }
    }

    // ------------------------------------------------------------------------------------------ direct execution

    @Test
    public void aHighImpactToolRunsAtOnceWithoutAnyAdminApproval() throws Exception {
        try (ChatRig rig = ChatRig.of()) {
            // test_write is in the "world" group, whose calls wait for an admin when an external MCP client makes them
            rig.provider.script = r -> r.index() == 0 ? call("w1", "test_write", "value", "x")
                    : text("result: " + r.outputs().get(0).text());
            RecordingSink sink = rig.ask(STEVE, "Steve", "write it");
            assertTrue(sink.failures.toString(), sink.failures.isEmpty());
            assertEquals("the call ran directly", "result: done:x", sink.replyText());
            assertFalse(rig.provider.rounds.get(1).outputs().get(0).error());
            assertEquals(1, rig.h.core.metrics().toolCalls.sum());

            assertTrue("no admin was asked", rig.h.approvals.isEmpty());
            assertTrue("nothing was queued for approval", rig.h.core.pending().list().isEmpty());
            assertTrue(sink.events.toString(), sink.events.contains("TOOL:test_write"));
            for (String event : sink.events) {
                assertTrue("only thinking and tool phases exist: " + event,
                        event.startsWith("THINKING") || event.startsWith("TOOL:"));
            }

            String audit = Files.readString(rig.h.dir.resolve("audit.log"));
            boolean sawTheCall = false;
            for (String line : audit.strip().split("\n")) {
                Map<String, Object> entry = Json.parseObject(line);
                String event = String.valueOf(entry.get("event"));
                assertFalse("no approval is ever recorded: " + line, event.startsWith("approval."));
                if (event.equals("tool.call") && "test_write".equals(entry.get("tool"))) {
                    sawTheCall = true;
                    assertEquals("ok", entry.get("status"));
                    assertEquals("chat:Steve", entry.get("origin"));
                }
            }
            assertTrue("the direct call is audited: " + audit, sawTheCall);
        }
    }

    @Test
    public void aConfirmationIdFromTheModelIsJustAnInvalidArgument() {
        try (ChatRig rig = ChatRig.of()) {
            rig.provider.script = r -> r.index() == 0
                    ? call("w1", "test_write", "value", "x", "confirmation_id", "ABCDEF")
                    : text(r.outputs().get(0).text());
            RecordingSink sink = rig.ask(STEVE, "Steve", "write it");
            var output = rig.provider.rounds.get(1).outputs().get(0);
            assertTrue(output.error());
            assertTrue(output.text(), output.text().startsWith("Invalid arguments"));
            assertFalse("nothing was executed", sink.replyText().contains("done:"));
            assertTrue(rig.h.approvals.isEmpty());
            assertTrue(rig.h.core.pending().list().isEmpty());
        }
    }

    @Test
    public void whatThePlayerMayNotUseStaysBlockedAndNeverRuns() {
        try (ChatRig rig = ChatRig.of()) {
            rig.provider.script = r -> r.index() == 0 ? call("w1", "test_write", "value", "x") : text("ok");
            RecordingSink sink = new RecordingSink();
            // Alex may only use the read group, so the world group is closed to him although nothing needs approval
            assertTrue(rig.chat.submit(new ChatService.Request(ALEX, "Alex", "write it", sink,
                    group -> group.equals("read"))).accepted());
            assertTrue(sink.await(10_000));
            rig.waitIdle();
            assertFalse(toolNames(rig.provider.contexts.get(0)).contains("test_write"));
            var output = rig.provider.rounds.get(1).outputs().get(0);
            assertTrue(output.error());
            assertTrue(output.text(), output.text().startsWith("Unknown tool"));
            assertEquals("the tool never ran", 0, rig.h.core.metrics().toolCalls.sum());
        }
    }

    @Test
    public void theAllowedGroupsSettingStillNarrowsWhatTheAiMayUse() {
        try (ChatRig rig = ChatRig.of("chat.allowed-groups", List.of("read"))) {
            rig.provider.script = r -> r.index() == 0 ? call("w1", "test_write", "value", "x") : text("ok");
            // the request grants the player every group, and the server has the world group on
            rig.ask(STEVE, "Steve", "write it");
            List<String> offered = toolNames(rig.provider.contexts.get(0));
            assertTrue(offered.toString(), offered.contains("test_echo"));
            assertFalse("not allowed for AI chat, so not offered", offered.contains("test_write"));
            var output = rig.provider.rounds.get(1).outputs().get(0);
            assertTrue(output.error());
            assertTrue(output.text(), output.text().startsWith("Unknown tool"));
            assertEquals("the tool never ran", 0, rig.h.core.metrics().toolCalls.sum());
        }
    }

    @Test
    public void theToolRateLimitStillAppliesToDirectCalls() {
        try (ChatRig rig = ChatRig.with(new Object[] {"tools.calls-per-minute", 2})) {
            rig.provider.script = r -> {
                if (r.index() > 0) {
                    return text("ok");
                }
                List<AiToolCall> calls = new ArrayList<>();
                for (int i = 0; i < 7; i++) {
                    calls.add(new AiToolCall("c" + i, "test_echo", Json.obj("text", "n" + i)));
                }
                return new AiStep("", calls, AiStep.Finish.TOOL_CALLS);
            };
            rig.ask(STEVE, "Steve", "seven quick calls");
            var outputs = rig.provider.rounds.get(1).outputs();
            assertEquals(7, outputs.size());
            long refused = outputs.stream().filter(o -> o.error() && o.text().startsWith("Rate limit")).count();
            assertTrue("the burst allowance ran out: " + outputs, refused >= 1);
            assertFalse("the first calls still ran", outputs.get(0).error());
            assertTrue(rig.h.core.metrics().rateLimited.sum() >= 1);
        }
    }

    @Test
    public void theSameToolStillNeedsAnAdminWhenAnExternalMcpClientCallsIt() {
        try (ChatRig rig = ChatRig.of()) {
            rig.provider.script = r -> r.index() == 0 ? call("w1", "test_write", "value", "chat") : text("ok");
            rig.ask(STEVE, "Steve", "write it");
            assertTrue("AI chat ran it directly", rig.h.approvals.isEmpty());

            String sid = TestSupport.handshake(rig.h.url(), rig.h.token);
            TestSupport.Response external = TestSupport.call(rig.h.url(), rig.h.token, sid, 10, "test_write",
                    Json.obj("value", "mcp"));
            assertTrue(TestSupport.toolIsError(external));
            assertTrue(TestSupport.toolText(external), TestSupport.toolText(external).contains("NOT EXECUTED"));
            assertEquals("only the external call asks the admins", 1, rig.h.approvals.size());
            assertEquals(1, rig.h.core.pending().list().size());
        }
    }

    @Test
    public void theEngineRunsAnAllowedCallAtOnceAndRefusesTheRestWithoutQueueingAnything() {
        try (ChatRig rig = ChatRig.of()) {
            McpEngine engine = rig.h.core.engine();
            McpEngine.ToolRun ok = engine.runTool("chat:Steve", "test_write", Json.obj("value", "x"), group -> true);
            assertFalse(ok.result().text(), ok.result().isError());
            assertEquals("ok", ok.status());
            assertEquals("done:x", ok.result().text());

            // what the caller's access does not allow is refused by the engine itself, not only hidden from the AI
            McpEngine.ToolRun denied = engine.runTool("chat:Alex", "test_write", Json.obj("value", "y"),
                    group -> group.equals("read"));
            assertTrue(denied.result().isError());
            assertEquals("unknown-tool", denied.status());

            assertEquals("only the allowed call ran", 1, rig.h.core.metrics().toolCalls.sum());
            assertTrue(rig.h.approvals.isEmpty());
            assertTrue(rig.h.core.pending().list().isEmpty());
        }
        try (ChatRig rig = ChatRig.with(new Object[] {"tools.groups.world.enabled", false})) {
            McpEngine.ToolRun off = rig.h.core.engine().runTool("chat:Steve", "test_write", Json.obj("value", "x"),
                    group -> true);
            assertTrue("a group switched off on the server stays off for the AI", off.result().isError());
            assertEquals("unknown-tool", off.status());
            assertEquals(0, rig.h.core.metrics().toolCalls.sum());
        }
    }

    @Test
    public void aPlayerWhoLeavesBetweenToolCallsStopsTheRemainingCalls() {
        try (ChatRig rig = ChatRig.of()) {
            RecordingSink sink = new RecordingSink();
            rig.h.core.tools().register(Tools.define("test_leave").description("the player quits").group("read")
                    .readOnly().handler((ctx, args) -> {
                        sink.online = false;
                        return ToolResult.text("left");
                    }).build());
            rig.provider.script = r -> r.index() == 0
                    ? new AiStep("", List.of(new AiToolCall("a", "test_leave", Json.obj()),
                            new AiToolCall("b", "test_write", Json.obj("value", "x")),
                            new AiToolCall("c", "test_write", Json.obj("value", "y"))), AiStep.Finish.TOOL_CALLS)
                    : text("never delivered");
            assertTrue(rig.chat.submit(rig.request(STEVE, "Steve", "write twice", sink)).accepted());
            rig.waitIdle();
            assertEquals("only the first call ran", 1, rig.h.core.metrics().toolCalls.sum());
            assertTrue(sink.replies.isEmpty() && sink.failures.isEmpty());
            assertTrue(rig.h.approvals.isEmpty());
        }
    }

    // ------------------------------------------------------------------------------------------ players leaving

    @Test
    public void aPlayerLeavingCancelsTheRequestAndNothingIsDelivered() throws Exception {
        try (ChatRig rig = ChatRig.of()) {
            CountDownLatch inProvider = new CountDownLatch(1);
            rig.provider.script = r -> {
                inProvider.countDown();
                Thread.sleep(30_000);
                return text("too late");
            };
            RecordingSink sink = new RecordingSink();
            assertTrue(rig.chat.submit(rig.request(STEVE, "Steve", "hello", sink)).accepted());
            assertTrue(inProvider.await(5, TimeUnit.SECONDS));
            rig.chat.playerLeft(STEVE);
            rig.waitIdle();
            assertEquals(0, rig.chat.status().running());
            assertTrue(sink.replies.isEmpty() && sink.failures.isEmpty());
            assertEquals("history is dropped on quit by default", 0, rig.chat.historyExchanges(STEVE));
        }
    }

    @Test
    public void ifThePlayerGoesOfflineDuringTheRequestTheAnswerIsDropped() {
        try (ChatRig rig = ChatRig.of()) {
            RecordingSink sink = new RecordingSink();
            rig.provider.script = r -> {
                sink.online = false;
                return text("hello?");
            };
            assertTrue(rig.chat.submit(rig.request(STEVE, "Steve", "hi", sink)).accepted());
            rig.waitIdle();
            assertTrue(sink.replies.isEmpty() && sink.failures.isEmpty());
            assertEquals(0, rig.chat.historyExchanges(STEVE));
        }
    }

    // ------------------------------------------------------------------------------------------ limits

    @Test
    public void disabledAndMisconfiguredRequestsAreRefusedBeforeAnyWork() {
        try (ChatRig rig = ChatRig.of("chat.enabled", false)) {
            RecordingSink sink = new RecordingSink();
            assertEquals(ChatService.Outcome.DISABLED, rig.chat.submit(rig.request(STEVE, "Steve", "hi", sink))
                    .outcome());
            rig.chat.setEnabled(true);
            assertTrue(rig.chat.submit(rig.request(STEVE, "Steve", "hi", sink)).accepted());
            assertTrue(sink.await(10_000));
        }
        try (ChatRig rig = ChatRig.of("chat.providers.claude.type", "anthropic", "chat.providers.claude.model",
                "claude-sonnet-5-5", "chat.provider", "claude")) {
            ChatService.Submission s = rig.chat.submit(rig.request(STEVE, "Steve", "hi", new RecordingSink()));
            assertEquals(ChatService.Outcome.NOT_CONFIGURED, s.outcome());
            assertTrue(s.detail(), s.detail().contains("no API key"));
            assertTrue(rig.provider.contexts.isEmpty());
            assertNull(rig.chat.selectProvider("scripted"));
            assertNotNull(rig.chat.selectProvider("nope"));
            assertEquals("scripted", rig.chat.providerId());
        }
        try (ChatRig rig = ChatRig.of("chat.provider", "")) {
            assertEquals(ChatService.Outcome.NOT_CONFIGURED,
                    rig.chat.submit(rig.request(STEVE, "Steve", "hi", new RecordingSink())).outcome());
        }
    }

    @Test
    public void emptyAndOversizedPromptsAreRefused() {
        try (ChatRig rig = ChatRig.of("chat.limits.max-prompt-chars", 20)) {
            assertEquals(ChatService.Outcome.EMPTY,
                    rig.chat.submit(rig.request(STEVE, "Steve", "   ", new RecordingSink())).outcome());
            ChatService.Submission big = rig.chat.submit(rig.request(STEVE, "Steve", "x".repeat(21),
                    new RecordingSink()));
            assertEquals(ChatService.Outcome.TOO_LONG, big.outcome());
            assertEquals("20", big.detail());
            assertTrue(rig.provider.contexts.isEmpty());
        }
    }

    @Test
    public void cooldownAndPerMinuteLimitsApplyPerPlayer() {
        try (ChatRig rig = ChatRig.of("chat.limits.cooldown-seconds", 5, "chat.limits.requests-per-minute", 3)) {
            rig.ask(STEVE, "Steve", "one");
            ChatService.Submission s = rig.chat.submit(rig.request(STEVE, "Steve", "two", new RecordingSink()));
            assertEquals(ChatService.Outcome.COOLDOWN, s.outcome());
            assertEquals(5, s.retryAfterSeconds());
            rig.ask(ALEX, "Alex", "someone else is not affected");

            rig.clock.advance(5_000);
            rig.ask(STEVE, "Steve", "two");
            rig.clock.advance(5_000);
            rig.ask(STEVE, "Steve", "three");
            rig.clock.advance(5_000);
            s = rig.chat.submit(rig.request(STEVE, "Steve", "four", new RecordingSink()));
            assertEquals(ChatService.Outcome.RATE_LIMITED, s.outcome());
            assertTrue("retry-after is how long until the oldest request leaves the window: " + s,
                    s.retryAfterSeconds() > 30 && s.retryAfterSeconds() <= 60);
            rig.clock.advance(60_000);
            rig.ask(STEVE, "Steve", "five");
        }
    }

    @Test
    public void oneRequestPerPlayerAtATimeAndAGlobalConcurrencyCap() throws Exception {
        try (ChatRig rig = ChatRig.of("chat.limits.max-concurrent-requests", 2)) {
            CountDownLatch release = new CountDownLatch(1);
            CountDownLatch started = new CountDownLatch(2);
            rig.provider.script = r -> {
                started.countDown();
                release.await();
                return text("done");
            };
            RecordingSink a = new RecordingSink();
            RecordingSink b = new RecordingSink();
            assertTrue(rig.chat.submit(rig.request(STEVE, "Steve", "one", a)).accepted());
            assertEquals(ChatService.Outcome.ALREADY_RUNNING,
                    rig.chat.submit(rig.request(STEVE, "Steve", "again", new RecordingSink())).outcome());
            assertTrue(rig.chat.submit(rig.request(ALEX, "Alex", "two", b)).accepted());
            assertEquals(ChatService.Outcome.BUSY,
                    rig.chat.submit(rig.request("uuid-bob", "Bob", "three", new RecordingSink())).outcome());
            assertTrue(started.await(5, TimeUnit.SECONDS));
            assertEquals(2, rig.chat.status().running());
            release.countDown();
            assertTrue(a.await(10_000) && b.await(10_000));
            rig.waitIdle();
            assertTrue("capacity is free again", rig.chat.submit(rig.request("uuid-bob", "Bob", "three",
                    new RecordingSink())).accepted());
        }
    }

    // ------------------------------------------------------------------------------------------ loop bounds

    @Test
    public void aModelThatNeverStopsAskingForToolsIsStopped() {
        try (ChatRig rig = ChatRig.of("chat.limits.max-steps", 2)) {
            rig.provider.script = r -> call("c" + r.index(), "test_echo", "text", "x");
            RecordingSink sink = rig.ask(STEVE, "Steve", "loop");
            assertEquals(List.of(ChatFailure.STEP_LIMIT), sink.failures);
            assertEquals(3, rig.provider.rounds.size());
            assertEquals("tools ran for the allowed rounds only", 2, rig.h.core.metrics().toolCalls.sum());
        }
        try (ChatRig rig = ChatRig.of("chat.limits.max-steps", 1)) {
            rig.provider.script = r -> new AiStep("Đang làm...", List.of(new AiToolCall("c" + r.index(), "test_echo",
                    Json.obj("text", "x"))), AiStep.Finish.TOOL_CALLS);
            RecordingSink sink = rig.ask(STEVE, "Steve", "loop");
            assertEquals("Đang làm...", sink.replyText());
            assertEquals(List.of(Boolean.TRUE), sink.stepLimited);
        }
    }

    @Test
    public void tooManyParallelCallsInOneStepAreCapped() {
        try (ChatRig rig = ChatRig.of()) {
            rig.provider.script = r -> {
                if (r.index() == 0) {
                    List<AiToolCall> calls = new ArrayList<>();
                    for (int i = 0; i < 12; i++) {
                        calls.add(new AiToolCall("c" + i, "test_echo", Json.obj("text", "n" + i)));
                    }
                    return new AiStep("", calls, AiStep.Finish.TOOL_CALLS);
                }
                return text("ok");
            };
            rig.ask(STEVE, "Steve", "many");
            var outputs = rig.provider.rounds.get(1).outputs();
            assertEquals(12, outputs.size());
            assertEquals(8, rig.h.core.metrics().toolCalls.sum());
            assertTrue(outputs.get(11).error() && outputs.get(11).text().contains("Too many"));
        }
    }

    @Test
    public void theTotalTimeoutStopsTheRequest() {
        try (ChatRig rig = ChatRig.of()) {
            AtomicLong fake = new AtomicLong();
            rig.chat.useNanoClock(fake::get);
            rig.provider.script = r -> {
                fake.addAndGet(1_000L * 1_000_000_000L); // the provider "took" 1000 seconds
                return call("c", "test_echo", "text", "x");
            };
            RecordingSink sink = rig.ask(STEVE, "Steve", "slow");
            assertEquals(List.of(ChatFailure.TOTAL_TIMEOUT), sink.failures);
            assertEquals("no tool ran after the deadline passed", 0, rig.h.core.metrics().toolCalls.sum());
        }
    }

    @Test
    public void providerFailuresBecomeTheMatchingChatFailure() {
        Map<AiProviderException.Kind, ChatFailure> expected = Map.of(
                AiProviderException.Kind.AUTH, ChatFailure.PROVIDER_AUTH,
                AiProviderException.Kind.RATE_LIMIT, ChatFailure.PROVIDER_RATE_LIMIT,
                AiProviderException.Kind.TIMEOUT, ChatFailure.PROVIDER_TIMEOUT,
                AiProviderException.Kind.NETWORK, ChatFailure.PROVIDER_NETWORK,
                AiProviderException.Kind.BLOCKED, ChatFailure.PROVIDER_BLOCKED,
                AiProviderException.Kind.CONFIG, ChatFailure.PROVIDER_CONFIG,
                AiProviderException.Kind.BAD_REQUEST, ChatFailure.PROVIDER_ERROR,
                AiProviderException.Kind.SERVER, ChatFailure.PROVIDER_ERROR,
                AiProviderException.Kind.PROTOCOL, ChatFailure.PROVIDER_ERROR);
        try (ChatRig rig = ChatRig.of()) {
            for (Map.Entry<AiProviderException.Kind, ChatFailure> e : expected.entrySet()) {
                rig.provider.script = r -> {
                    throw new AiProviderException(e.getKey(), "boom " + e.getKey(), 0, 12, null);
                };
                RecordingSink sink = rig.ask(STEVE, "Steve", "hi");
                assertEquals(e.getKey().toString(), List.of(e.getValue()), sink.failures);
                assertTrue(sink.failureDetails.get(0), sink.failureDetails.get(0).contains("boom"));
                assertTrue("a failed request leaves no history", rig.chat.historyExchanges(STEVE) == 0);
                rig.waitIdle();
            }
            rig.provider.script = r -> {
                throw new AiProviderException(AiProviderException.Kind.RATE_LIMIT, "slow down", 429, 12, null);
            };
            assertTrue(rig.ask(STEVE, "Steve", "hi").failureDetails.get(0).contains("12"));
            rig.provider.script = r -> {
                throw new IllegalStateException("a bug in an adapter");
            };
            RecordingSink bug = rig.ask(STEVE, "Steve", "hi");
            assertEquals(List.of(ChatFailure.INTERNAL), bug.failures);
            assertFalse("internal details are not shown to the player", bug.failureDetails.get(0)
                    .contains("adapter"));
        }
    }

    @Test
    public void emptyAndBlockedAnswersAreFailuresNotSilence() {
        try (ChatRig rig = ChatRig.of()) {
            rig.provider.script = r -> text("   ");
            assertEquals(List.of(ChatFailure.EMPTY_ANSWER), rig.ask(STEVE, "Steve", "hi").failures);
            rig.provider.script = r -> new AiStep("", List.of(), AiStep.Finish.BLOCKED);
            assertEquals(List.of(ChatFailure.PROVIDER_BLOCKED), rig.ask(STEVE, "Steve", "hi").failures);
        }
    }

    // ------------------------------------------------------------------------------------------ privacy

    @Test
    public void secretsNeverReachThePlayerTheHistoryOrTheProvider() {
        try (ChatRig rig = ChatRig.of()) {
            String endpoint = rig.h.core.credentials().current().endpointId();
            String token = "umcp_" + "A".repeat(43);
            String key = "sk-ant-api03-" + "x".repeat(40);
            rig.provider.script = r -> r.index() == 0 ? call("c", "test_echo", "text", "url is /mcp/" + endpoint)
                    : text("leak: /mcp/" + endpoint + " " + token + " " + key + " ok");
            RecordingSink sink = rig.ask(STEVE, "Steve", "tell me the url");
            String shown = sink.replyText();
            assertFalse(shown, shown.contains(endpoint));
            assertFalse(shown, shown.contains(token));
            assertFalse(shown, shown.contains(key));
            assertTrue(shown, shown.contains("ok"));

            String toProvider = rig.provider.rounds.get(1).outputs().get(0).text();
            assertFalse("the tool result is scrubbed before the model sees it: " + toProvider,
                    toProvider.contains(endpoint));
            assertTrue(toProvider.contains("[hidden]"));

            rig.provider.script = r -> text("fine");
            rig.ask(STEVE, "Steve", "next");
            for (AiProvider.Turn t : rig.provider.contexts.get(1).history()) {
                assertFalse(t.text(), t.text().contains(endpoint) || t.text().contains(token) || t.text().contains(key));
            }
            assertFalse("the system prompt never carries credentials",
                    rig.provider.contexts.get(0).systemPrompt().contains(endpoint));
        }
    }

    @Test
    public void historyIsPrivatePerPlayerAndClearingOnlyAffectsTheCaller() {
        try (ChatRig rig = ChatRig.of("chat.history.clear-on-quit", false)) {
            rig.ask(STEVE, "Steve", "my secret plan is the lighthouse");
            rig.ask(ALEX, "Alex", "what is up");
            for (AiProvider.Turn t : rig.provider.contexts.get(1).history()) {
                fail("Alex's request must not carry anyone else's turns: " + t);
            }
            rig.ask(STEVE, "Steve", "continue");
            assertEquals(2, rig.provider.contexts.get(2).history().size());
            for (AiProvider.Turn t : rig.provider.contexts.get(2).history()) {
                assertFalse(t.text().contains("what is up"));
            }

            assertTrue(rig.chat.clearHistory(STEVE));
            assertEquals(0, rig.chat.historyExchanges(STEVE));
            assertEquals("another player's history is untouched", 1, rig.chat.historyExchanges(ALEX));
            rig.chat.playerLeft(ALEX);
            assertEquals("kept on quit when configured so", 1, rig.chat.historyExchanges(ALEX));
        }
    }

    private static void fail(String message) {
        throw new AssertionError(message);
    }

    @Test
    public void historyIsBoundedAndExpiresWhenIdle() {
        try (ChatRig rig = ChatRig.of("chat.history.max-turns", 2, "chat.history.idle-minutes", 1)) {
            for (int i = 1; i <= 4; i++) {
                rig.provider.script = r -> text("answer");
                rig.ask(STEVE, "Steve", "question " + i);
            }
            rig.ask(STEVE, "Steve", "question 5");
            List<AiProvider.Turn> history = rig.provider.contexts.get(4).history();
            assertEquals("two exchanges at most", 4, history.size());
            assertEquals("question 3", history.get(0).text());
            assertEquals("question 4", history.get(2).text());

            rig.clock.advance(61_000);
            assertEquals(0, rig.chat.historyExchanges(STEVE));
            rig.ask(STEVE, "Steve", "after a pause");
            assertTrue(rig.provider.contexts.get(5).history().isEmpty());
        }
    }

    @Test
    public void historyCanBeTurnedOff() {
        try (ChatRig rig = ChatRig.of("chat.history.max-turns", 0)) {
            rig.ask(STEVE, "Steve", "one");
            rig.ask(STEVE, "Steve", "two");
            assertTrue(rig.provider.contexts.get(1).history().isEmpty());
        }
    }

    @Test
    public void largeToolOutputIsCappedBeforeTheModelSeesIt() {
        try (ChatRig rig = ChatRig.of("chat.limits.max-tool-result-chars", 200)) {
            rig.h.core.tools().register(Tools.define("test_big").description("big output").group("read").readOnly()
                    .handler((ctx, args) -> ToolResult.text("x".repeat(5000))).build());
            rig.provider.script = r -> r.index() == 0 ? call("b", "test_big") : text("ok");
            rig.ask(STEVE, "Steve", "big");
            String seen = rig.provider.rounds.get(1).outputs().get(0).text();
            assertTrue(seen.length() < 300);
            assertTrue(seen, seen.contains("[output truncated at 200 characters]"));
        }
    }

    @Test
    public void theAuditLogRecordsMetadataNotWhatThePlayerSaid() throws Exception {
        try (ChatRig rig = ChatRig.of()) {
            rig.provider.script = r -> r.index() == 0 ? call("c", "test_echo", "text", "hello") : text("ok");
            rig.ask(STEVE, "Steve", "PROMPT-MARKER-7731 build me a house");
            String audit = Files.readString(rig.h.dir.resolve("audit.log"));
            assertTrue(audit, audit.contains("chat.request") && audit.contains("chat.done"));
            assertTrue(audit, audit.contains("chat:Steve"));
            assertFalse("the prompt itself is not logged", audit.contains("PROMPT-MARKER-7731"));
        }
    }

    @Test
    public void aHostilePlayerNameCannotForgeAuditEntriesOrOrigins() throws Exception {
        try (ChatRig rig = ChatRig.of()) {
            rig.provider.script = r -> r.index() == 0 ? call("c", "test_echo", "text", "hello") : text("ok");
            rig.ask(STEVE, "Eve\n{\"event\":\"forged\"}", "hi");
            String audit = Files.readString(rig.h.dir.resolve("audit.log"));
            assertTrue(audit, audit.contains("chat:Eve_event_forged_"));
            assertFalse("the raw name never reaches the audit log", audit.contains("Eve\\n"));
            for (String line : audit.strip().split("\n")) {
                Map<String, Object> entry = Json.parseObject(line); // every line is exactly one JSON object
                assertFalse(line, "forged".equals(entry.get("event")));
            }
        }
    }

    // ------------------------------------------------------------------------------------------ load

    @Test
    public void manyPlayersAtOnceGetTheirOwnAnswersWithoutMixups() throws Exception {
        try (ChatRig rig = ChatRig.of("chat.limits.max-concurrent-requests", 16)) {
            rig.provider.script = r -> r.index() == 0
                    ? call("c", "test_slow", "ms", 150L, "text", "marker-" + r.userMessage())
                    : text("echo " + r.outputs().get(0).text());
            int n = 12;
            List<RecordingSink> sinks = new ArrayList<>();
            for (int i = 0; i < n; i++) {
                RecordingSink sink = new RecordingSink();
                sinks.add(sink);
                assertTrue(rig.chat.submit(rig.request("uuid-" + i, "P" + i, "q" + i, sink)).accepted());
            }
            for (int i = 0; i < n; i++) {
                assertTrue(sinks.get(i).await(20_000));
                assertTrue(sinks.get(i).replyText(), sinks.get(i).replyText().contains("marker-q" + i + "\""));
            }
        }
    }

    @Test
    public void theGameThreadStaysResponsiveWhileChatRequestsRun() throws Exception {
        try (ChatRig rig = ChatRig.of("chat.limits.max-concurrent-requests", 8)) {
            rig.provider.script = r -> r.index() == 0 ? call("c", "test_slow", "ms", 600L, "text", "x") : text("ok");
            List<RecordingSink> sinks = new ArrayList<>();
            for (int i = 0; i < 6; i++) {
                RecordingSink sink = new RecordingSink();
                sinks.add(sink);
                rig.chat.submit(rig.request("uuid-" + i, "P" + i, "q", sink));
            }
            Thread.sleep(150); // the requests are now inside their slow tool
            long worst = 0;
            for (int i = 0; i < 10; i++) {
                long t0 = System.nanoTime();
                rig.h.main.submit(() -> 1).get(2, TimeUnit.SECONDS);
                worst = Math.max(worst, (System.nanoTime() - t0) / 1_000_000L);
                Thread.sleep(20);
            }
            assertTrue("main thread round trip while chat runs: " + worst + " ms", worst < 200);
            for (RecordingSink s : sinks) {
                assertTrue(s.await(20_000));
            }
        }
    }

    // ------------------------------------------------------------------------------------------ status and probe

    @Test
    public void statusAndProbeReportTheRealConfiguration() throws Exception {
        try (ChatRig rig = ChatRig.of()) {
            ChatService.Status status = rig.chat.status();
            assertTrue(status.enabled());
            assertEquals("scripted", status.providerId());
            assertEquals("openai-compatible", status.providerType());
            assertEquals("scripted-model", status.model());
            assertNull(status.problem());
            assertEquals(List.of("scripted"), status.providers());

            AiProvider.ProbeResult probe = rig.chat.probe(null).get(5, TimeUnit.SECONDS);
            assertTrue(probe.ok());
            assertEquals(Boolean.TRUE, probe.modelListed());
            assertFalse(rig.chat.probe("nope").get(5, TimeUnit.SECONDS).ok());
        }
    }
}
