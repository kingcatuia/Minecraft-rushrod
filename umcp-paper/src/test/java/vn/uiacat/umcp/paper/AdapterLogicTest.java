package vn.uiacat.umcp.paper;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.Test;
import vn.uiacat.umcp.core.auth.RotateScope;
import vn.uiacat.umcp.core.chat.ChatFailure;
import vn.uiacat.umcp.core.chat.ChatService;
import vn.uiacat.umcp.core.mcp.McpEngine;
import vn.uiacat.umcp.core.mcp.ToolPolicy;
import vn.uiacat.umcp.core.mcp.ToolRegistry;
import vn.uiacat.umcp.core.mcp.ToolResult;
import vn.uiacat.umcp.core.mcp.Tools;
import vn.uiacat.umcp.paper.chat.ChatAccess;

/**
 * Tests of the plugin's own logic that needs no Minecraft classes: the message table, the /umcp command rules and the
 * per-player tool permissions of AI chat. They say nothing about how Paper behaves.
 */
public class AdapterLogicTest {
    private static final Pattern PLACEHOLDER = Pattern.compile("\\{(\\d+)}");

    private static Predicate<String> permissions(String... nodes) {
        Set<String> set = Set.of(nodes);
        return set::contains;
    }

    private static Predicate<String> everything() {
        return node -> true;
    }

    private static Cmd.Parsed parse(String line) {
        return Cmd.parse(line.isEmpty() ? new String[0] : line.split(" "));
    }

    // ------------------------------------------------------------------------------------------ Msg

    @Test
    public void everyMessageExistsInBothLanguagesWithTheSamePlaceholders() {
        for (Msg m : Msg.values()) {
            String en = m.template("en");
            String vi = m.template("vi");
            assertFalse(m + " has no English text", en.isBlank());
            assertFalse(m + " has no Vietnamese text", vi.isBlank());
            assertEquals(m + ": placeholders differ between the languages", placeholders(en), placeholders(vi));
            for (String text : List.of(en, vi)) {
                assertFalse(m + " contains a colour code", text.indexOf((char) 0xA7) >= 0);
                for (int i = 0; i < text.length(); i++) {
                    assertFalse(m + " contains a control character", Character.isISOControl(text.charAt(i)));
                }
            }
        }
    }

    private static Set<Integer> placeholders(String template) {
        Set<Integer> found = new LinkedHashSet<>();
        Matcher m = PLACEHOLDER.matcher(template);
        while (m.find()) {
            found.add(Integer.parseInt(m.group(1)));
        }
        return found;
    }

    @Test
    public void aMessageIsOnlyIdenticalInBothLanguagesWhenItIsMeantToBe() {
        Set<Msg> sameByDesign = Set.of(Msg.CRED_ENDPOINT, Msg.TOOLS_NAMES, Msg.TEST_LINE, Msg.EXPORT_FAILED,
                Msg.CHAT_PROVIDER_UNKNOWN, Msg.FAIL_DETAIL, Msg.LOG_CONFIG_PROBLEM);
        for (Msg m : Msg.values()) {
            if (m.template("en").equals(m.template("vi"))) {
                assertTrue(m + " looks untranslated", sameByDesign.contains(m));
            }
        }
    }

    @Test
    public void placeholdersAreFilledAndMissingOnesStayVisible() {
        assertEquals("a x b {1}", Msg.fill("a {0} b {1}", "x"));
        assertEquals("1-2-1", Msg.fill("{0}-{1}-{0}", 1, 2));
        assertEquals("no braces", Msg.fill("no braces", "unused"));
        assertEquals("{x} {} { 0}", Msg.fill("{x} {} { 0}", "y"));
        assertEquals("{0}", Msg.fill("{0}"));
        assertEquals("null", Msg.fill("{0}", new Object[] {null}));
        assertEquals("Approved AB12CD. The AI client must repeat its call with confirmation_id AB12CD.",
                Msg.CONFIRM_OK.text("en", "AB12CD"));
    }

    @Test
    public void englishIsUsedOnlyWhenAskedForAndVietnameseOtherwise() {
        assertEquals(Msg.DENY_OK.template("en").replace("{0}", "X"), Msg.DENY_OK.text("en", "X"));
        assertEquals(Msg.DENY_OK.template("en").replace("{0}", "X"), Msg.DENY_OK.text("EN", "X"));
        assertEquals("Đã từ chối X.", Msg.DENY_OK.text("vi", "X"));
        assertEquals("Đã từ chối X.", Msg.DENY_OK.text(null, "X"));
    }

    // ------------------------------------------------------------------------------------------ Cmd.parse

    @Test
    public void simpleCommandsParseAndExtraWordsAreRejected() {
        assertEquals(Cmd.Sub.HELP, parse("").sub());
        assertEquals(Cmd.Sub.HELP, parse("help").sub());
        assertEquals(Cmd.Sub.HELP, parse("?").sub());
        assertEquals(Cmd.Sub.STATUS, parse("status").sub());
        assertEquals(Cmd.Sub.STATUS, parse("STATUS").sub());
        assertEquals(Cmd.Sub.RESTART, parse("restart").sub());
        assertEquals(Cmd.Sub.RESTART, parse("reload").sub());
        for (String word : List.of("credentials", "tools", "test", "sessions", "export", "pending")) {
            assertTrue(word, parse(word).ok());
            Cmd.Parsed extra = parse(word + " surprise");
            assertFalse(word + " takes no arguments", extra.ok());
            assertEquals(Msg.BAD_ARGUMENT, extra.error());
            assertEquals("surprise", extra.errorArg());
        }
        Cmd.Parsed unknown = parse("frobnicate");
        assertEquals(Msg.UNKNOWN_SUBCOMMAND, unknown.error());
        assertEquals("frobnicate", unknown.errorArg());
        assertFalse(parse("help me").ok());
    }

    @Test
    public void regenerateAndRevokeTakeAScopeAndAConfirmationInAnyOrder() {
        for (String word : List.of("regenerate", "revoke")) {
            Cmd.Parsed plain = parse(word);
            assertTrue(plain.ok());
            assertEquals("the default is everything", RotateScope.ALL, plain.scope());
            assertFalse("nothing is confirmed by default", plain.confirm());

            assertEquals(RotateScope.TOKEN, parse(word + " token").scope());
            assertEquals(RotateScope.ENDPOINT, parse(word + " endpoint").scope());
            assertEquals(RotateScope.ALL, parse(word + " all").scope());
            assertTrue(parse(word + " confirm").confirm());
            assertEquals(RotateScope.ALL, parse(word + " confirm").scope());

            Cmd.Parsed a = parse(word + " token confirm");
            Cmd.Parsed b = parse(word + " confirm token");
            assertEquals(RotateScope.TOKEN, a.scope());
            assertTrue(a.confirm());
            assertEquals(a, b);
            Cmd.Parsed shout = parse(word.toUpperCase() + " Endpoint CONFIRM");
            assertEquals(RotateScope.ENDPOINT, shout.scope());
            assertTrue(shout.confirm());

            assertEquals(Msg.BAD_ARGUMENT, parse(word + " bogus").error());
            assertFalse("two scopes are ambiguous", parse(word + " token endpoint").ok());
            assertFalse(parse(word + " confirm confirm").ok());
            assertFalse(parse(word + " token confirm now").ok());
        }
    }

    @Test
    public void approvalsNeedExactlyOneId() {
        assertEquals(Msg.CONFIRM_USAGE, parse("confirm").error());
        assertEquals(Msg.DENY_USAGE, parse("deny").error());
        assertEquals(Msg.BAD_ARGUMENT, parse("confirm a b").error());
        Cmd.Parsed ok = parse("confirm AB12CD");
        assertTrue(ok.ok());
        assertEquals(Cmd.Sub.CONFIRM, ok.sub());
        assertEquals("AB12CD", ok.arg());
        assertEquals(Cmd.Sub.DENY, parse("deny ab12cd").sub());
        assertEquals("ab12cd", parse("deny ab12cd").arg());
    }

    @Test
    public void chatSubCommandsParse() {
        assertEquals(Cmd.ChatAction.INFO, parse("chat").chat());
        assertEquals(Cmd.ChatAction.STATUS, parse("chat status").chat());
        assertEquals(Cmd.ChatAction.ON, parse("chat on").chat());
        assertEquals(Cmd.ChatAction.OFF, parse("chat OFF").chat());
        assertEquals(Cmd.ChatAction.CLEAR, parse("chat clear").chat());
        assertEquals(null, parse("chat clear").arg());
        assertEquals("Steve", parse("chat clear Steve").arg());
        assertEquals("all", parse("chat clear all").arg());
        assertEquals(Cmd.ChatAction.PROVIDER, parse("chat provider").chat());
        assertEquals(null, parse("chat provider").arg());
        assertEquals("anthropic", parse("chat provider anthropic").arg());

        assertEquals(Msg.CHAT_USAGE, parse("chat bogus").error());
        assertEquals(Msg.BAD_ARGUMENT, parse("chat on now").error());
        assertEquals("now", parse("chat on now").errorArg());
        assertEquals(Msg.BAD_ARGUMENT, parse("chat clear a b").error());
        assertEquals(Msg.BAD_ARGUMENT, parse("chat provider a b").error());
    }

    // ------------------------------------------------------------------------------------------ Cmd.allowed / visible

    @Test
    public void everyCommandNeedsTheRightPermissionAndOnlyThat() {
        Predicate<String> nobody = permissions();
        assertTrue("help is open to everyone", Cmd.allowed(parse(""), nobody));
        for (String line : List.of("status", "restart", "tools", "test", "sessions", "credentials", "regenerate",
                "revoke", "export", "pending", "confirm X", "deny X", "chat", "chat status", "chat on",
                "chat off", "chat clear", "chat clear Steve", "chat provider")) {
            assertFalse(line + " must be refused without any permission", Cmd.allowed(parse(line), nobody));
            assertTrue(line + " must work for someone with every permission", Cmd.allowed(parse(line), everything()));
        }

        Predicate<String> admin = permissions(Perm.ADMIN);
        for (String line : List.of("status", "restart", "tools", "test", "sessions")) {
            assertTrue(line, Cmd.allowed(parse(line), admin));
        }
        for (String line : List.of("credentials", "regenerate", "revoke", "export", "pending", "confirm X",
                "deny X", "chat on")) {
            assertFalse(line + " is not covered by umcp.admin", Cmd.allowed(parse(line), admin));
        }

        Predicate<String> credentials = permissions(Perm.CREDENTIALS);
        for (String line : List.of("credentials", "regenerate token confirm", "revoke", "export")) {
            assertTrue(line, Cmd.allowed(parse(line), credentials));
        }
        assertFalse(Cmd.allowed(parse("status"), credentials));
        assertFalse(Cmd.allowed(parse("confirm X"), credentials));

        Predicate<String> approver = permissions(Perm.CONFIRM);
        for (String line : List.of("pending", "confirm X", "deny X")) {
            assertTrue(line, Cmd.allowed(parse(line), approver));
        }
        assertFalse(Cmd.allowed(parse("regenerate"), approver));
    }

    @Test
    public void aPlayerWhoMayChatCanSeeAndClearOnlyTheirOwnConversation() {
        Predicate<String> player = permissions(Perm.CHAT_USE);
        assertTrue(Cmd.allowed(parse("chat"), player));
        assertTrue(Cmd.allowed(parse("chat clear"), player));
        assertFalse("clearing somebody else's history is an admin job", Cmd.allowed(parse("chat clear Steve"), player));
        assertFalse(Cmd.allowed(parse("chat clear all"), player));
        for (String line : List.of("chat on", "chat off", "chat provider", "chat provider x", "chat status")) {
            assertFalse(line, Cmd.allowed(parse(line), player));
        }
        assertFalse(Cmd.allowed(parse("status"), player));

        Predicate<String> chatAdmin = permissions(Perm.CHAT_ADMIN);
        for (String line : List.of("chat", "chat status", "chat on", "chat off", "chat clear", "chat clear Steve",
                "chat clear all", "chat provider", "chat provider x")) {
            assertTrue(line, Cmd.allowed(parse(line), chatAdmin));
        }
        assertFalse("chat administration is not server administration", Cmd.allowed(parse("restart"), chatAdmin));
    }

    @Test
    public void helpListsOnlyWhatTheSenderMayRun() {
        assertTrue(Cmd.visible(permissions()).isEmpty());
        assertEquals(List.of(Cmd.Sub.CHAT), Cmd.visible(permissions(Perm.CHAT_USE)));
        assertEquals(List.of(Cmd.Sub.PENDING, Cmd.Sub.CONFIRM, Cmd.Sub.DENY), Cmd.visible(permissions(Perm.CONFIRM)));
        assertEquals(Set.of(Cmd.Sub.values()).size() - 1, Cmd.visible(everything()).size());
        assertFalse(Cmd.visible(everything()).contains(Cmd.Sub.HELP));
    }

    @Test
    public void helpShowsEachCommandOnceInAStableOrder() {
        assertTrue(Cmd.help(permissions()).isEmpty());
        assertEquals(List.of(Msg.HELP_CHAT), Cmd.help(permissions(Perm.CHAT_USE)));
        assertEquals(List.of(Msg.HELP_APPROVALS), Cmd.help(permissions(Perm.CONFIRM)));
        assertEquals("pending, confirm and deny share one help line", 1,
                Cmd.help(permissions(Perm.CONFIRM)).stream().filter(m -> m == Msg.HELP_APPROVALS).count());
        List<Msg> all = Cmd.help(everything());
        assertEquals(List.of(Msg.HELP_STATUS, Msg.HELP_CREDENTIALS, Msg.HELP_REGENERATE, Msg.HELP_REVOKE,
                Msg.HELP_RESTART, Msg.HELP_TOOLS, Msg.HELP_TEST, Msg.HELP_SESSIONS, Msg.HELP_EXPORT,
                Msg.HELP_APPROVALS, Msg.HELP_CHAT), all);
        assertTrue("the chat help line names the prefix", Msg.HELP_CHAT.template("en").contains("{0}"));
    }

    // ------------------------------------------------------------------------------------------ Cmd.complete

    private static final Cmd.Suggestions LIVE = new Cmd.Suggestions() {
        @Override
        public List<String> pendingIds() {
            return List.of("AB12CD", "AB99ZZ", "XY34EF");
        }

        @Override
        public List<String> providerIds() {
            return List.of("anthropic", "openai", "gemini");
        }

        @Override
        public List<String> playerNames() {
            return List.of("Steve", "Alex", "stevie");
        }
    };

    private static List<String> complete(Predicate<String> has, String... args) {
        return Cmd.complete(args, has, LIVE);
    }

    @Test
    public void tabCompletionOffersOnlyWhatTheSenderMayUse() {
        assertEquals(List.of("chat"), complete(permissions(Perm.CHAT_USE), ""));
        assertEquals(List.of(), complete(permissions(), ""));
        List<String> all = complete(everything(), "");
        assertTrue(all.toString(), all.containsAll(List.of("status", "credentials", "regenerate", "revoke", "restart",
                "tools", "test", "sessions", "export", "pending", "confirm", "deny", "chat")));
        assertFalse("help is not offered as a completion", all.contains("help"));
        assertEquals(List.of("regenerate", "restart"), complete(everything(), "re").stream()
                .filter(s -> !s.equals("revoke")).sorted().toList());
        assertEquals(List.of("status"), complete(everything(), "STA"));
    }

    @Test
    public void tabCompletionOfScopesAndConfirmation() {
        Predicate<String> all = everything();
        assertEquals(List.of("token", "endpoint", "all", "confirm"), complete(all, "regenerate", ""));
        assertEquals(List.of("token"), complete(all, "regenerate", "t"));
        assertEquals("a scope is chosen once", List.of("confirm"), complete(all, "regenerate", "token", ""));
        assertEquals(List.of("token", "endpoint", "all"), complete(all, "revoke", "confirm", ""));
        assertEquals(List.of(), complete(all, "regenerate", "token", "confirm", ""));
        assertEquals(List.of(), complete(permissions(Perm.ADMIN), "regenerate", ""));
    }

    @Test
    public void tabCompletionOfApprovalsAndChat() {
        Predicate<String> all = everything();
        assertEquals(List.of("AB12CD", "AB99ZZ", "XY34EF"), complete(all, "confirm", ""));
        assertEquals(List.of("AB12CD", "AB99ZZ"), complete(all, "deny", "ab"));
        assertEquals(List.of(), complete(permissions(Perm.ADMIN), "confirm", ""));
        assertEquals("only one id is taken", List.of(), complete(all, "confirm", "AB12CD", ""));

        assertEquals("a player is offered only what they may run", List.of("clear"),
                complete(permissions(Perm.CHAT_USE), "chat", ""));
        assertEquals(List.of("status", "clear", "on", "off", "provider"), complete(permissions(Perm.CHAT_ADMIN), "chat", ""));
        assertEquals(List.of("provider"), complete(permissions(Perm.CHAT_ADMIN), "chat", "pr"));
        assertEquals(List.of("Steve", "stevie"), complete(permissions(Perm.CHAT_ADMIN), "chat", "clear", "ste"));
        assertEquals(List.of("Steve", "Alex", "stevie", "all"), complete(permissions(Perm.CHAT_ADMIN), "chat", "clear", ""));
        assertEquals("a player may not pick somebody else", List.of(), complete(permissions(Perm.CHAT_USE), "chat", "clear", ""));
        assertEquals(List.of("anthropic"), complete(permissions(Perm.CHAT_ADMIN), "chat", "provider", "an"));
        assertEquals(List.of(), complete(permissions(), "chat", ""));
        assertEquals(List.of(), complete(all, "bogus", ""));
    }

    @Test
    public void whatTabCompletionOffersIsAlwaysWhatTheSenderMayRun() {
        List<Predicate<String>> senders = List.of(permissions(), permissions(Perm.ADMIN), permissions(Perm.CREDENTIALS),
                permissions(Perm.CONFIRM), permissions(Perm.CHAT_USE), permissions(Perm.CHAT_ADMIN),
                permissions(Perm.ADMIN, Perm.CHAT_USE), everything());
        for (Predicate<String> has : senders) {
            for (String first : complete(has, "")) {
                // confirm/deny need an id and so do not parse on their own; their ids are checked below.
                Cmd.Parsed p = parse(first);
                if (p.ok()) {
                    assertTrue("/umcp " + first + " is offered, so it must be allowed", Cmd.allowed(p, has));
                } else {
                    assertTrue(first, first.equals("confirm") || first.equals("deny"));
                    assertTrue("/umcp " + first + " is offered, so its id form must be allowed",
                            Cmd.allowed(parse(first + " X"), has));
                }
            }
            for (String action : complete(has, "chat", "")) {
                assertTrue("/umcp chat " + action + " is offered, so it must be allowed",
                        Cmd.allowed(parse("chat " + action), has));
            }
            for (String word : List.of("confirm", "deny")) {
                for (String id : complete(has, word, "")) {
                    assertTrue(Cmd.allowed(parse(word + " " + id), has));
                }
            }
            for (String word : List.of("regenerate", "revoke")) {
                for (String next : complete(has, word, "")) {
                    assertTrue(Cmd.allowed(parse(word + " " + next), has));
                }
            }
            for (String target : complete(has, "chat", "clear", "")) {
                assertTrue(Cmd.allowed(parse("chat clear " + target), has));
            }
            for (String target : complete(has, "chat", "provider", "")) {
                assertTrue(Cmd.allowed(parse("chat provider " + target), has));
            }
        }
    }

    // ------------------------------------------------------------------------------------------ ChatAccess

    @Test
    public void aSnapshotHoldsExactlyThePermissionsTheWholeNodeSays() {
        List<String> groups = List.of("read", "chat", "player", "world", "admin", "console", "custom");
        McpEngine.ToolAccess access = ChatAccess.snapshot(groups,
                permissions("umcp.chat.tools.read", "umcp.chat.tools.world", "umcp.chat.tools.custom"));
        assertTrue(access.allows("read"));
        assertTrue(access.allows("world"));
        assertTrue(access.allows("custom"));
        assertFalse(access.allows("player"));
        assertFalse(access.allows("chat"));
        assertFalse(access.allows("admin"));
        assertFalse("a group that is not known gets nothing", access.allows("brand-new"));
        assertFalse(access.allows(null));
    }

    @Test
    public void theConsoleGroupIsNeverGrantedWhateverThePermissionSays() {
        McpEngine.ToolAccess access = ChatAccess.snapshot(List.of("read", "console"), everything());
        assertTrue(access.allows("read"));
        assertFalse(access.allows("console"));
    }

    @Test
    public void aSnapshotDoesNotFollowLaterChanges() {
        Set<String> held = new HashSet<>(Set.of("umcp.chat.tools.read", "umcp.chat.tools.world"));
        List<String> groups = new ArrayList<>(List.of("read", "world"));
        McpEngine.ToolAccess access = ChatAccess.snapshot(groups, held::contains);
        held.remove("umcp.chat.tools.world");
        groups.add("player");
        held.add("umcp.chat.tools.player");
        assertTrue("the request already running keeps what it had", access.allows("world"));
        assertFalse("and does not gain what came later", access.allows("player"));
        assertTrue(ChatAccess.snapshot(groups, held::contains).allows("player"));
    }

    @Test
    public void knownGroupsIncludeBuiltInAndCustomOnes() {
        ToolRegistry registry = new ToolRegistry();
        Set<String> before = ChatAccess.knownGroups(registry);
        assertTrue(before.containsAll(ToolPolicy.BUILTIN_GROUPS));
        assertFalse(before.contains("extension"));
        registry.register(Tools.define("ext_tool").description("from another plugin").group("extension")
                .readOnly().handler((ctx, args) -> ToolResult.text("ok")).build());
        assertTrue(ChatAccess.knownGroups(registry).contains("extension"));
    }

    @Test
    public void everyOutcomeAndFailureHasAMessage() {
        for (ChatService.Outcome o : ChatService.Outcome.values()) {
            assertNotNull(o.name(), ChatAccess.rejection(o));
        }
        assertEquals(Msg.CHAT_COOLDOWN, ChatAccess.rejection(ChatService.Outcome.COOLDOWN));
        assertEquals(Msg.CHAT_RATE_LIMITED, ChatAccess.rejection(ChatService.Outcome.RATE_LIMITED));
        assertEquals(Msg.CHAT_TOO_LONG, ChatAccess.rejection(ChatService.Outcome.TOO_LONG));
        assertEquals(Msg.CHAT_ALREADY_RUNNING, ChatAccess.rejection(ChatService.Outcome.ALREADY_RUNNING));
        assertEquals(Msg.CHAT_BUSY, ChatAccess.rejection(ChatService.Outcome.BUSY));
        Set<Msg> seen = new HashSet<>();
        for (ChatFailure f : ChatFailure.values()) {
            Msg m = ChatAccess.failure(f);
            assertNotNull(f.name(), m);
            if (f != ChatFailure.INTERNAL) {
                assertTrue("each failure kind has its own wording: " + f, seen.add(m));
            }
        }
        assertEquals(Msg.FAIL_PROVIDER_AUTH, ChatAccess.failure(ChatFailure.PROVIDER_AUTH));
        assertEquals(Msg.FAIL_INTERNAL, ChatAccess.failure(ChatFailure.INTERNAL));
    }

    // ------------------------------------------------------------------------------------------ plugin.yml

    private static List<String> pluginYmlLines() throws IOException {
        try (InputStream in = Perm.class.getResourceAsStream("/plugin.yml")) {
            assertNotNull("plugin.yml must be on the class path (src/main/resources)", in);
            List<String> lines = new ArrayList<>();
            try (BufferedReader r = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
                String line;
                while ((line = r.readLine()) != null) {
                    lines.add(line);
                }
            }
            return lines;
        }
    }

    @Test
    public void pluginYmlDeclaresExactlyThePermissionsTheCodeChecks() throws IOException {
        Set<String> declared = new LinkedHashSet<>();
        boolean inPermissions = false;
        for (String line : pluginYmlLines()) {
            if (line.startsWith("permissions:")) {
                inPermissions = true;
                continue;
            }
            if (inPermissions && !line.isBlank() && !line.startsWith(" ") && !line.startsWith("#")) {
                inPermissions = false;
            }
            Matcher m = Pattern.compile("^  (umcp\\.[A-Za-z0-9_.-]+):\\s*$").matcher(line);
            if (inPermissions && m.matches()) {
                declared.add(m.group(1));
            }
        }
        Set<String> expected = new LinkedHashSet<>(List.of(Perm.ADMIN, Perm.CREDENTIALS, Perm.CONFIRM, Perm.CHAT_USE,
                Perm.CHAT_ADMIN));
        for (String group : ToolPolicy.BUILTIN_GROUPS) {
            if (!group.equals("console")) {
                expected.add(Perm.CHAT_TOOLS_PREFIX + group);
            }
        }
        assertEquals(expected, declared);
        assertFalse("the console group must never be grantable to AI chat",
                declared.contains(Perm.CHAT_TOOLS_PREFIX + "console"));
    }

    @Test
    public void pluginYmlNamesTheMainClassTheCommandAndTheAuthor() throws IOException {
        String text = String.join("\n", pluginYmlLines());
        assertTrue(text.contains("main: vn.uiacat.umcp.paper.UmcpPlugin"));
        assertTrue(Pattern.compile("(?m)^commands:\\s*\\n  umcp:").matcher(text).find());
        assertTrue(text.contains("King Cat Uia"));
        assertTrue(text.contains("name: UniversalMinecraftMCP"));
    }
}
