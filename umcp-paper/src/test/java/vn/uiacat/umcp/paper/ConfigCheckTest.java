package vn.uiacat.umcp.paper;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.Test;
import vn.uiacat.umcp.core.config.ConfigSource;
import vn.uiacat.umcp.core.config.UmcpSettings;
import vn.uiacat.umcp.core.mcp.ToolPolicy;

public class ConfigCheckTest {
    private static final Set<String> GROUPS = Set.copyOf(ToolPolicy.BUILTIN_GROUPS);

    private static List<String> findings(String yaml) {
        Map<String, Object> map = MiniYaml.parse(yaml);
        ConfigSource file = ConfigSource.ofMap(map);
        ConfigCheck.Tracker tracker = new ConfigCheck.Tracker(file);
        UmcpSettings core = UmcpSettings.parse(tracker, name -> null);
        PaperSettings.parse(tracker, new java.util.ArrayList<>());
        return ConfigCheck.findings(file, tracker, core, GROUPS);
    }

    @Test
    public void aFileThatUsesOnlyKnownKeysHasNoFindings() {
        assertEquals(List.of(), findings(String.join("\n",
                "language: \"en\"",
                "server:",
                "  port: 9000",
                "chat:",
                "  enabled: true",
                "  limits:",
                "    max-steps: 4",
                "  allowed-groups: [\"read\", \"world\"]",
                "tools:",
                "  groups:",
                "    world:",
                "      enabled: true",
                "")));
        assertEquals(List.of(), findings(""));
    }

    @Test
    public void aMisspelledKeyIsFound() {
        List<String> f = findings(String.join("\n",
                "chat:",
                "  limits:",
                "    max-step: 4",
                "tools:",
                "  groups:",
                "    world:",
                "      enabled: true",
                "      requre-confirmation: false",
                ""));
        assertEquals(2, f.size());
        assertTrue(f.get(0), f.get(0).contains("'chat.limits.max-step'"));
        assertTrue(f.get(1), f.get(1).contains("'tools.groups.world.requre-confirmation'"));
    }

    @Test
    public void aWholeUnknownSectionIsFoundKeyByKey() {
        List<String> f = findings("extras:\n  a: 1\n  b:\n    c: 2\n");
        assertEquals(2, f.size());
        assertTrue(f.get(0).contains("'extras.a'"));
        assertTrue(f.get(1).contains("'extras.b.c'"));
    }

    @Test
    public void aTopLevelValueWhereASectionBelongsIsFound() {
        List<String> f = findings("chat: true\n");
        assertEquals(1, f.size());
        assertTrue(f.get(0).contains("'chat'"));
    }

    @Test
    public void aStrayFieldInAProviderIsFoundAndItsValueIsNeverRepeated() {
        List<String> f = findings(String.join("\n",
                "chat:",
                "  providers:",
                "    openai:",
                "      type: \"openai\"",
                "      api_key: \"TOP-SECRET-VALUE\"",
                ""));
        assertEquals(1, f.size());
        assertTrue(f.get(0), f.get(0).contains("'chat.providers.openai.api_key'"));
        assertFalse("a finding must not leak the value", f.get(0).contains("TOP-SECRET-VALUE"));
    }

    @Test
    public void aToolGroupThatDoesNotExistIsFound() {
        List<String> f = findings("tools:\n  groups:\n    wrold:\n      enabled: true\n");
        assertEquals(1, f.size());
        assertTrue(f.get(0), f.get(0).contains("tools.groups.wrold"));
    }

    @Test
    public void anAllowedChatGroupThatDoesNotExistIsFound() {
        List<String> f = findings("chat:\n  allowed-groups: [\"read\", \"wolrd\"]\n");
        assertEquals(1, f.size());
        assertTrue(f.get(0), f.get(0).contains("'wolrd'"));
    }

    @Test
    public void theConsoleGroupInTheChatListIsLeftToTheSettingsWarning() {
        // ChatSettings drops it and warns on its own; reporting it a second time would only be noise.
        assertEquals(List.of(), findings("chat:\n  allowed-groups: [\"read\", \"console\"]\n"));
    }

    @Test
    public void aGroupOfARegisteredToolCountsAsKnown() {
        Map<String, Object> map = MiniYaml.parse("tools:\n  groups:\n    extra:\n      enabled: true\n");
        ConfigSource file = ConfigSource.ofMap(map);
        ConfigCheck.Tracker tracker = new ConfigCheck.Tracker(file);
        UmcpSettings core = UmcpSettings.parse(tracker, name -> null);
        Set<String> withExtra = new java.util.HashSet<>(GROUPS);
        withExtra.add("extra");
        assertEquals(List.of(), ConfigCheck.findings(file, tracker, core, withExtra));
        assertEquals(1, ConfigCheck.findings(file, tracker, core, GROUPS).size());
    }

    @Test
    public void leavesListEveryValueOnceListsAndEmptySectionsIncluded() {
        Map<String, Object> map = new LinkedHashMap<>(MiniYaml.parse(String.join("\n",
                "a: 1",
                "b:",
                "  c: [1, 2]",
                "  d:",
                "    e: \"x\"",
                "f: []",
                "")));
        map.put("g", new LinkedHashMap<String, Object>()); // an empty section, e.g. "g: {}"
        assertEquals(Set.of("a", "b.c", "b.d.e", "f", "g"), ConfigCheck.leaves(ConfigSource.ofMap(map)));
    }

    @Test
    public void theTrackerPassesValuesThroughAndRemembersWhatWasAsked() {
        Map<String, Object> map = MiniYaml.parse("n: 5\nb: true\ns: \"x\"\nl: [\"p\", \"q\"]\nsec:\n  k: 1\n");
        ConfigCheck.Tracker t = new ConfigCheck.Tracker(ConfigSource.ofMap(map));
        assertEquals(5, t.getInt("n", 0));
        assertTrue(t.getBoolean("b", false));
        assertEquals("x", t.getString("s", ""));
        assertEquals(List.of("p", "q"), t.getStringList("l"));
        assertEquals(Set.of("k"), t.getKeys("sec"));
        assertTrue(t.contains("n"));
        assertFalse(t.contains("missing"));
        assertEquals(Set.of("n", "b", "s", "l", "missing"), t.read());
        assertEquals(Set.of("sec"), t.sections());
    }
}
