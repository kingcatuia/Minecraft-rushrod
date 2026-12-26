package vn.uiacat.umcp.paper;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.junit.Test;
import vn.uiacat.umcp.core.chat.ChatSettings;
import vn.uiacat.umcp.core.chat.ProviderSettings;
import vn.uiacat.umcp.core.config.ConfigSource;
import vn.uiacat.umcp.core.config.UmcpSettings;
import vn.uiacat.umcp.core.mcp.ToolPolicy;

/**
 * The config.yml that ships in the jar is read by the real settings classes. It must be accepted without a problem,
 * document exactly the keys the code reads (a typo in the file or a key the code forgot would show up here), and say
 * exactly what the code defaults to, so the file never lies about the behaviour of an untouched install.
 */
public class ConfigFileTest {

    private static final class Loaded {
        UmcpSettings core;
        PaperSettings paper;
        final List<String> paperProblems = new ArrayList<>();
        ConfigSource file;
        ConfigCheck.Tracker recording;
    }

    private static String shippedText() throws IOException {
        try (InputStream in = ConfigFileTest.class.getResourceAsStream("/config.yml")) {
            assertNotNull("config.yml must be in src/main/resources", in);
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private static Map<String, Object> shipped() throws IOException {
        return MiniYaml.parse(shippedText());
    }

    private static Loaded load(Map<String, Object> map) {
        // No environment variable may leak into the result.
        return load(map, name -> null);
    }

    private static Loaded load(Map<String, Object> map, java.util.function.Function<String, String> env) {
        Loaded l = new Loaded();
        l.file = ConfigSource.ofMap(map);
        l.recording = new ConfigCheck.Tracker(l.file);
        l.core = UmcpSettings.parse(l.recording, env);
        l.paper = PaperSettings.parse(l.recording, l.paperProblems);
        return l;
    }

    /** Dotted paths of every value in the map; a list counts as one value. */
    private static Set<String> leaves(Map<String, Object> map) {
        Set<String> out = new TreeSet<>();
        collect("", map, out);
        return out;
    }

    private static void collect(String prefix, Map<?, ?> map, Set<String> out) {
        for (Map.Entry<?, ?> e : map.entrySet()) {
            String path = prefix + e.getKey();
            if (e.getValue() instanceof Map) {
                collect(path + ".", (Map<?, ?>) e.getValue(), out);
            } else {
                out.add(path);
            }
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> section(Map<String, Object> root, String... path) {
        Map<String, Object> cur = root;
        for (String p : path) {
            cur = (Map<String, Object>) cur.get(p);
        }
        return cur;
    }

    // ------------------------------------------------------------------------------------------------------ tests

    @Test
    public void theShippedFileIsAcceptedWithoutProblemsOrWarnings() throws IOException {
        Loaded l = load(shipped());
        assertEquals(List.of(), l.core.fatalProblems());
        assertEquals(List.of(), l.core.problems());
        assertEquals(List.of(), l.core.warnings());
        assertEquals(List.of(), l.paperProblems);
    }

    @Test
    public void everyKeyInTheFileIsOneTheCodeReads() throws IOException {
        Map<String, Object> file = shipped();
        Set<String> unread = new TreeSet<>(leaves(file));
        unread.removeAll(load(file).recording.read());
        assertEquals("keys that no code reads (a typo, or a setting that was removed)", Set.of(), unread);
    }

    @Test
    public void everyKeyTheCodeReadsIsDocumentedInTheFile() throws IOException {
        Map<String, Object> file = shipped();
        Set<String> undocumented = new TreeSet<>(load(file).recording.read());
        undocumented.removeAll(leaves(file));
        assertEquals("settings the code reads but config.yml does not list", Set.of(), undocumented);
    }

    @Test
    public void theRecordingActuallySeesTheSettingsCode() throws IOException {
        // Guards against the two tests above passing vacuously if the code stopped going through ConfigSource.
        Set<String> read = load(shipped()).recording.read();
        for (String canary : List.of("language", "server.port", "server.tls.keystore", "auth.mode",
                "security.failed-auth.max-failures", "transport.max-sessions", "tools.timeout-ms",
                "tools.groups.world.enabled", "tools.groups.console.require-confirmation",
                "tools.limits.fill-max-blocks", "tools.run-command.allowed", "audit.keep-files", "chat.prefix",
                "chat.limits.max-steps", "chat.history.clear-on-quit", "chat.display.max-lines",
                "chat.providers.openai.model", "chat.providers.gemini.api-key-env", "chat.listener-priority",
                "commands.confirm-destructive", "logging.debug")) {
            assertTrue("not read: " + canary, read.contains(canary));
        }
        assertTrue(load(shipped()).recording.sections().contains("chat.providers"));
        assertTrue(load(shipped()).recording.sections().contains("tools.groups"));
    }

    @Test
    public void theShippedFileHasNoStrayKeysAndNoUnknownGroups() throws IOException {
        Map<String, Object> file = shipped();
        Loaded l = load(file);
        assertEquals(List.of(), ConfigCheck.findings(l.file, l.recording, l.core, ToolPolicy.BUILTIN_GROUPS));
        // The runtime key finder and this test's own walk over the nested maps must agree on what the file contains.
        assertEquals(leaves(file), ConfigCheck.leaves(l.file));
    }

    @Test
    public void keysFromTheEnvironmentDoNotMakeTheFileLookMistyped() throws IOException {
        // The recommended setup: the key is in an environment variable and api-key stays empty in the file.
        Set<String> variables = Set.of("ANTHROPIC_API_KEY", "OPENAI_API_KEY", "GEMINI_API_KEY");
        Loaded l = load(shipped(), name -> variables.contains(name) ? "test-key-value" : null);
        for (String id : List.of("anthropic", "openai", "gemini")) {
            assertTrue(id, l.core.chat.providers.get(id).keySource().startsWith("env:"));
        }
        assertEquals(List.of(), ConfigCheck.findings(l.file, l.recording, l.core, ToolPolicy.BUILTIN_GROUPS));
        assertEquals(List.of(), l.core.warnings());
    }

    @Test
    public void theFileSaysExactlyWhatTheCodeDefaultsTo() throws IOException {
        Loaded fromFile = load(shipped());
        Loaded fromNothing = load(new LinkedHashMap<>());
        compare("", fromNothing.core, fromFile.core);
        compare("", fromNothing.paper, fromFile.paper);
        // The chat provider examples are the one deliberate difference: nothing to compare them with.
        assertEquals(Set.of(), fromNothing.core.chat.providers.keySet());
        assertEquals(Set.of("anthropic", "openai", "gemini"), fromFile.core.chat.providers.keySet());
    }

    private static void compare(String prefix, Object expected, Object actual) {
        for (Field f : expected.getClass().getFields()) {
            if (Modifier.isStatic(f.getModifiers())) {
                continue;
            }
            String name = prefix + f.getName();
            try {
                Object e = f.get(expected);
                Object a = f.get(actual);
                if (e instanceof ToolPolicy) {
                    for (String group : ToolPolicy.BUILTIN_GROUPS) {
                        assertEquals(name + "." + group + ".enabled",
                                ((ToolPolicy) e).enabled(group), ((ToolPolicy) a).enabled(group));
                        assertEquals(name + "." + group + ".requireConfirmation",
                                ((ToolPolicy) e).requiresConfirmation(group),
                                ((ToolPolicy) a).requiresConfirmation(group));
                    }
                } else if (e instanceof ChatSettings) {
                    compare(name + ".", e, a);
                } else if (e instanceof Map) {
                    continue; // chat providers: examples versus none
                } else {
                    assertEquals(name, e, a);
                }
            } catch (IllegalAccessException ex) {
                throw new AssertionError(ex);
            }
        }
    }

    @Test
    public void noSecretIsShippedInTheFile() throws IOException {
        Map<String, Object> file = shipped();
        Loaded l = load(file);
        assertEquals("", l.core.tlsKeystorePassword());
        assertEquals("", section(file, "server", "tls").get("keystore-password"));
        for (Map.Entry<String, ProviderSettings> e : l.core.chat.providers.entrySet()) {
            assertFalse(e.getKey() + " must not ship with a key", e.getValue().hasKey());
            assertEquals("", section(file, "chat", "providers", e.getKey()).get("api-key"));
        }
        String text = shippedText();
        // A sanity net for the one mistake that matters: a real-looking key pasted into the sample.
        assertFalse(text.matches("(?s).*\\bsk-[A-Za-z0-9_-]{16,}.*"));
        assertFalse(text.matches("(?s).*\\bumcp_[A-Za-z0-9_-]{20,}.*"));
        assertFalse(text.matches("(?s).*\\bAIza[A-Za-z0-9_-]{20,}.*"));
    }

    @Test
    public void theUntouchedInstallIsTheCautiousOne() throws IOException {
        Loaded l = load(shipped());
        assertEquals("127.0.0.1", l.core.host);
        assertFalse(l.core.tlsEnabled);
        assertFalse(l.core.allowInsecurePublicBind);
        assertEquals("bearer", l.core.authMode.id());
        assertEquals("dynamic", l.core.endpointMode.name().toLowerCase(java.util.Locale.ROOT));
        assertEquals(List.of(), l.core.allowedOrigins);
        // Only read-only tools are switched on, and the rest ask an admin when an external client calls them.
        for (String group : ToolPolicy.BUILTIN_GROUPS) {
            assertEquals(group, group.equals("read"), l.core.toolPolicy.enabled(group));
            assertEquals(group, !group.equals("read"), l.core.toolPolicy.requiresConfirmation(group));
        }
        assertEquals(List.of(), l.paper.commandAllowlist);
        assertFalse(l.paper.captureCommandOutput);
        assertTrue(l.paper.confirmDestructiveCommands);
        assertFalse(l.paper.debug);
        // AI chat: off, private replies, and never able to reach the console group.
        assertFalse(l.core.chat.enabled);
        assertEquals("", l.core.chat.providerId);
        assertFalse(l.core.chat.publicReplies);
        assertEquals("@ai", l.core.chat.prefix);
        assertEquals(Set.of("read", "chat", "player", "world"), l.core.chat.allowedGroups);
        assertFalse(l.core.chat.allowedGroups.contains(ChatSettings.NEVER_FROM_CHAT));
        assertEquals("LOWEST", l.paper.chatListenerPriority);
    }

    @Test
    public void theFileListsEveryBuiltInToolGroupAndNothingElse() throws IOException {
        Map<String, Object> groups = section(shipped(), "tools", "groups");
        assertEquals(new LinkedHashSet<>(ToolPolicy.BUILTIN_GROUPS), groups.keySet());
        for (String group : ToolPolicy.BUILTIN_GROUPS) {
            assertEquals(Set.of("enabled", "require-confirmation"), section(shipped(), "tools", "groups", group).keySet());
        }
    }

    @Test
    public void theProviderExamplesAreWellFormedAndOnlyNeedAModelAndAKey() throws IOException {
        // Pretend the three documented environment variables are set (to an obvious dummy, never a real key).
        Loaded l = load(shipped(), name -> name.endsWith("_API_KEY") ? "dummy-value-not-a-key" : null);
        assertEquals(Set.of("anthropic", "openai", "gemini"), l.core.chat.providers.keySet());
        for (ProviderSettings p : l.core.chat.providers.values()) {
            assertTrue(p.id(), ProviderSettings.TYPES.contains(p.type()));
            assertEquals("the example id is also its type", p.id(), p.type());
            assertEquals(p.id(), ChatSettings.defaultBaseUrl(p.type()), p.baseUrl());
            assertTrue(p.id(), p.baseUrl().startsWith("https://"));
            // The model is deliberately empty: names change over time and none was verified against a real service.
            assertEquals(p.id(), "model is not set", p.problem(true));
            assertEquals("", p.model());
            assertTrue(p.id() + " reads its key from the variable the file names", p.hasKey());
            assertEquals("env:" + (p.id().equals("gemini") ? "GEMINI" : p.id().toUpperCase(java.util.Locale.ROOT))
                    + "_API_KEY", p.keySource());
        }
    }

    @Test
    public void theFileIsPlainUtf8WithUnixLineEndingsAndNoTabs() throws IOException {
        String text = shippedText();
        assertFalse("tabs are not allowed in YAML indentation", text.contains("\t"));
        assertFalse("keep LF line endings", text.contains("\r"));
        assertTrue(text.endsWith("\n"));
        assertFalse("no byte order mark", text.startsWith(String.valueOf((char) 0xFEFF)));
        assertTrue("the Vietnamese comments must survive the encoding", text.contains("Tác giả"));
    }
}
