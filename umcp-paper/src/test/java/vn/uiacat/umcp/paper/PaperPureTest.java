package vn.uiacat.umcp.paper;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.Test;
import vn.uiacat.umcp.core.config.ConfigSource;

/** Tests of the Minecraft-free parts of the adapter: its own settings, log cleaning and secret masking. */
public class PaperPureTest {
    private static final String ELLIPSIS = String.valueOf((char) 0x2026);


    private static Map<String, Object> map(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            m.put((String) kv[i], kv[i + 1]);
        }
        return m;
    }

    private static PaperSettings parse(Map<String, Object> root, List<String> problems) {
        return PaperSettings.parse(ConfigSource.ofMap(root), problems);
    }

    // ------------------------------------------------------------------------------------------ PaperSettings

    @Test
    public void defaultsAreTheDocumentedOnes() {
        List<String> problems = new ArrayList<>();
        PaperSettings s = parse(map(), problems);
        assertTrue(problems.toString(), problems.isEmpty());
        assertEquals(4096, s.fillMaxBlocks);
        assertEquals(512, s.fillBatchBlocks);
        assertEquals(64, s.giveMaxAmount);
        assertEquals(200, s.maxListEntries);
        assertEquals(8, s.scanMaxRadius);
        assertTrue(s.extraDeniedBlocks.isEmpty());
        assertTrue(s.extraDeniedItems.isEmpty());
        assertTrue("run_command allows nothing until an admin lists commands", s.commandAllowlist.isEmpty());
        assertFalse(s.captureCommandOutput);
        assertEquals("LOWEST", s.chatListenerPriority);
        assertTrue("destructive commands ask for confirmation by default", s.confirmDestructiveCommands);
        assertFalse(s.debug);
    }

    @Test
    public void valuesAreReadFromNestedSections() {
        Map<String, Object> root = map(
                "tools", map(
                        "limits", map("fill-max-blocks", 1000, "fill-batch-blocks", 100, "give-max-amount", 16,
                                "max-list-entries", 50, "scan-max-radius", 4),
                        "denied-blocks", List.of("TNT", "minecraft:Lava", " "),
                        "denied-items", List.of("netherite_ingot"),
                        "run-command", map("allowed", List.of("/Say", "time set", ""), "capture-output", true)),
                "chat", map("listener-priority", "high"),
                "commands", map("confirm-destructive", false),
                "logging", map("debug", true));
        List<String> problems = new ArrayList<>();
        PaperSettings s = parse(root, problems);
        assertTrue(problems.toString(), problems.isEmpty());
        assertEquals(1000, s.fillMaxBlocks);
        assertEquals(100, s.fillBatchBlocks);
        assertEquals(16, s.giveMaxAmount);
        assertEquals(50, s.maxListEntries);
        assertEquals(4, s.scanMaxRadius);
        assertEquals(Set.of("tnt", "lava"), s.extraDeniedBlocks);
        assertEquals(Set.of("netherite_ingot"), s.extraDeniedItems);
        assertEquals(List.of("say", "time set"), s.commandAllowlist);
        assertTrue(s.captureCommandOutput);
        assertEquals("HIGH", s.chatListenerPriority);
        assertFalse(s.confirmDestructiveCommands);
        assertTrue(s.debug);
    }

    @Test
    public void outOfRangeLimitsFallBackAndAreReported() {
        Map<String, Object> root = map("tools", map("limits", map(
                "fill-max-blocks", 0, "fill-batch-blocks", 5, "give-max-amount", 99999,
                "max-list-entries", -1, "scan-max-radius", 17)));
        List<String> problems = new ArrayList<>();
        PaperSettings s = parse(root, problems);
        assertEquals(5, problems.size());
        assertEquals(4096, s.fillMaxBlocks);
        assertEquals(512, s.fillBatchBlocks);
        assertEquals(64, s.giveMaxAmount);
        assertEquals(200, s.maxListEntries);
        assertEquals(8, s.scanMaxRadius);
        for (String p : problems) {
            assertTrue(p, p.startsWith("tools.limits.") && p.contains("must be between"));
        }
    }

    @Test
    public void onlyCancellingPrioritiesAreAccepted() {
        for (String ok : new String[] {"LOWEST", "low", "Normal", "HIGH", "highest"}) {
            List<String> problems = new ArrayList<>();
            PaperSettings s = parse(map("chat", map("listener-priority", ok)), problems);
            assertTrue(ok, problems.isEmpty());
            assertEquals(ok.toUpperCase(), s.chatListenerPriority);
        }
        for (String bad : new String[] {"MONITOR", "monitor", "", "urgent"}) {
            List<String> problems = new ArrayList<>();
            PaperSettings s = parse(map("chat", map("listener-priority", bad)), problems);
            assertEquals(bad, "LOWEST", s.chatListenerPriority);
            if (!bad.isEmpty()) {
                assertEquals(bad, 1, problems.size());
            }
        }
    }

    @Test
    public void keyNormalisationIgnoresCaseNamespaceAndBlanks() {
        assertEquals("tnt", PaperSettings.normalizeKey("  Minecraft:TNT "));
        assertEquals("tnt", PaperSettings.normalizeKey("tnt"));
        assertEquals("", PaperSettings.normalizeKey(null));
        assertEquals("other:tnt", PaperSettings.normalizeKey("other:tnt"));
        assertEquals(Set.of("a", "b"), PaperSettings.keys(List.of("A", "minecraft:b", "", "  ", "a")));
    }

    // ------------------------------------------------------------------------------------------ PaperLogger

    @Test
    public void logMessagesLoseLineBreaksAndControlCharacters() {
        assertEquals("one two three four", PaperLogger.clean("one\ntwo\rthree" + (char) 0 + "four"));
        assertEquals("a b", PaperLogger.clean("a\nb"));
        assertEquals("", PaperLogger.clean(null));
        assertEquals("", PaperLogger.clean(""));
    }

    @Test
    public void ordinaryTextIncludingVietnameseIsLeftAlone() {
        String vi = "Dịch vụ MCP đã khởi động tại http://127.0.0.1:8765/mcp";
        assertSame("no copy when nothing changes", vi, PaperLogger.clean(vi));
    }

    @Test
    public void aForgedSecondLogLineBecomesOneLine() {
        String cleaned = PaperLogger.clean("player joined\n[12:00:00 INFO]: [UMCP] token regenerated");
        assertFalse(cleaned.contains("\n"));
        assertEquals(1, cleaned.split("\n").length);
    }

    // ------------------------------------------------------------------------------------------ Mask

    @Test
    public void longSecretsShowOnlyTheirEnds() {
        assertEquals("AbCd" + ELLIPSIS + "KlMn", Mask.middle("AbCdEfGhIjKlMn"));
        assertFalse(Mask.middle("AbCdEfGhIjKlMn").contains("EfGhIj"));
    }

    @Test
    public void shortOrMissingSecretsAreHiddenCompletely() {
        assertEquals(ELLIPSIS, Mask.middle("abc"));
        assertEquals(ELLIPSIS, Mask.middle("123456789012")); // exactly 12 characters
        assertEquals("", Mask.middle(null));
        assertEquals("", Mask.middle(""));
        assertEquals("1234" + ELLIPSIS + "0123", Mask.middle("1234567890123")); // 13 characters: 4 + ellipsis + 4
    }

    @Test
    public void aUrlShowsAMaskedEndpointId() {
        String id = "q7Zk2mPpXc9RtVw1aB4eHs6uYd8LnGoJ";
        String masked = Mask.url("http://127.0.0.1:8765/mcp/" + id, id);
        assertFalse(masked, masked.contains(id));
        assertEquals("http://127.0.0.1:8765/mcp/q7Zk" + ELLIPSIS + "nGoJ", masked);
        assertEquals("http://h/mcp", Mask.url("http://h/mcp", null));
        assertEquals("http://h/mcp", Mask.url("http://h/mcp", ""));
        assertEquals("", Mask.url(null, id));
    }
}
