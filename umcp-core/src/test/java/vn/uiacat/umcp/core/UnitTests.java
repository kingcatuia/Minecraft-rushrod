package vn.uiacat.umcp.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.net.InetAddress;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.Test;
import vn.uiacat.umcp.core.chat.ChatSettings;
import vn.uiacat.umcp.core.chat.ProviderSettings;
import vn.uiacat.umcp.core.config.ConfigSource;
import vn.uiacat.umcp.core.config.UmcpSettings;
import vn.uiacat.umcp.core.json.Json;
import vn.uiacat.umcp.core.json.JsonException;
import vn.uiacat.umcp.core.security.Redactor;
import vn.uiacat.umcp.core.transport.Cidr;
import vn.uiacat.umcp.core.transport.ClientIp;

/** Small, fast tests of the building blocks. */
public class UnitTests {

    // ------------------------------------------------------------------ JSON

    @Test
    public void jsonRoundTripsAndKeepsTypes() throws Exception {
        String text = "{\"a\":1,\"b\":[true,null,\"x\\u00e9\\n\"],\"c\":{\"d\":1.5},\"e\":-9007199254740993}";
        Object parsed = Json.parse(text);
        Map<String, Object> m = Json.asObject(parsed);
        assertEquals(Long.valueOf(1), Json.asLong(m.get("a")));
        assertEquals("xé\n", Json.asArray(m.get("b")).get(2));
        assertEquals(Long.valueOf(-9007199254740993L), Json.asLong(m.get("e")));
        assertEquals(parsed, Json.parse(Json.write(parsed)));
    }

    @Test
    public void jsonRejectsMalformedAndAmbiguousInput() {
        String[] bad = {"", "{", "{\"a\":1,}", "{\"a\":1}x", "{\"a\":1,\"a\":2}", "[1,]", "{'a':1}", "nul",
                "\"\\ud800\"", "{\"a\":01}", "[\"\u0001\"]", "{\"a\":1}{\"b\":2}"};
        for (String s : bad) {
            try {
                Json.parse(s);
                fail("accepted: " + s);
            } catch (JsonException expected) {
                // good
            }
        }
        StringBuilder deep = new StringBuilder();
        for (int i = 0; i < 100; i++) {
            deep.append('[');
        }
        try {
            Json.parse(deep.toString());
            fail("nesting limit");
        } catch (JsonException expected) {
            // good
        }
    }

    @Test
    public void jsonEscapesControlCharactersAndQuotes() {
        String out = Json.write(Json.obj("t", "a\"b\\c\n\t\u0001\u2028"));
        assertFalse(out.contains("\n"));
        assertTrue(out.contains("\\u0001"));
        assertTrue(out.contains("\\\""));
    }

    // ------------------------------------------------------------------ networks

    @Test
    public void cidrMatchesIpv4AndIpv6WithoutDns() throws Exception {
        assertTrue(Cidr.parse("10.0.0.0/8").contains(InetAddress.getByAddress(new byte[]{10, 1, 2, 3})));
        assertFalse(Cidr.parse("10.0.0.0/8").contains(InetAddress.getByAddress(new byte[]{11, 0, 0, 1})));
        assertTrue(Cidr.parse("192.168.1.5").contains(Cidr.parseLiteral("192.168.1.5")));
        assertFalse(Cidr.parse("192.168.1.5").contains(Cidr.parseLiteral("192.168.1.6")));
        assertTrue(Cidr.parse("fd00::/8").contains(Cidr.parseLiteral("fd12:3456::1")));
        assertFalse(Cidr.parse("fd00::/8").contains(Cidr.parseLiteral("fe80::1")));
        assertTrue(Cidr.parse("::1").contains(Cidr.parseLiteral("[::1]")));
        assertNotNull(Cidr.parseLiteral("::ffff:1.2.3.4"));
        assertNull("host names are never resolved", Cidr.parseLiteral("example.com"));
        assertNull(Cidr.parseLiteral("1.2.3"));
        assertNull(Cidr.parseLiteral("1.2.3.256"));
        assertNull(Cidr.parseLiteral("1:2:3:4:5:6:7:8:9"));
        assertNull(Cidr.parseLiteral("1::2::3"));
        for (String bad : new String[]{"10.0.0.0/33", "::1/129", "nope", "10.0.0.0/x"}) {
            try {
                Cidr.parse(bad);
                fail("accepted " + bad);
            } catch (IllegalArgumentException expected) {
                // good
            }
        }
    }

    @Test
    public void clientIpOnlyBelievesForwardedForFromTrustedProxies() throws Exception {
        ClientIp none = new ClientIp(List.of());
        InetAddress peer = Cidr.parseLiteral("198.51.100.9");
        assertEquals("198.51.100.9", none.resolve(peer, List.of("1.1.1.1")));

        ClientIp proxies = new ClientIp(List.of("10.0.0.0/8", "127.0.0.1"));
        assertEquals("an untrusted peer cannot forge the header", "198.51.100.9",
                proxies.resolve(peer, List.of("1.1.1.1")));
        InetAddress proxy = Cidr.parseLiteral("10.1.1.1");
        assertEquals("203.0.113.5", proxies.resolve(proxy, List.of("203.0.113.5")));
        assertEquals("the right-most untrusted address wins, so a forged left part is ignored", "203.0.113.5",
                proxies.resolve(proxy, List.of("9.9.9.9, 203.0.113.5, 10.2.2.2")));
        assertEquals("garbage falls back to the peer", "10.1.1.1", proxies.resolve(proxy, List.of("not-an-ip")));
        assertEquals("10.1.1.1", proxies.resolve(proxy, List.of("10.9.9.9")));
        assertEquals("2001:db8:0:1::/64",
                ClientIp.bucketKey(ClientIp.normalize(Cidr.parseLiteral("2001:db8:0:1::7"))));
        assertEquals("203.0.113.5", ClientIp.bucketKey("203.0.113.5"));
    }

    // ------------------------------------------------------------------ settings

    private static UmcpSettings settings(Object... kv) {
        return UmcpSettings.parse(ConfigSource.ofMap(TestSupport.cfg(kv)), n -> null);
    }

    @Test
    public void defaultSettingsAreSafe() {
        UmcpSettings s = settings();
        assertTrue(s.fatalProblems().isEmpty());
        assertEquals("127.0.0.1", s.host);
        assertFalse("AI chat is off until the admin turns it on", s.chat.enabled);
        assertTrue(s.toolPolicy.enabled("read"));
        for (String g : List.of("chat", "admin", "player", "world", "console")) {
            assertFalse(g + " is off by default", s.toolPolicy.enabled(g));
            assertTrue(g + " needs approval", s.toolPolicy.requiresConfirmation(g));
        }
        assertFalse(s.toolPolicy.requiresConfirmation("read"));
    }

    @Test
    public void aProxyOnTheSameMachineIsTrustedByDefaultButNothingElse() {
        assertEquals(List.of("127.0.0.1", "::1"), settings().trustedProxies);
        assertEquals(List.of(), settings("server.trusted-proxies", List.of()).trustedProxies);
        assertEquals(10, settings().maxFailures);
    }

    @Test
    public void unsafeOrBrokenValuesAreReportedAndReplacedBySafeDefaults() {
        UmcpSettings pub = settings("server.host", "0.0.0.0");
        assertFalse(pub.fatalProblems().isEmpty());
        UmcpSettings optIn = settings("server.host", "0.0.0.0", "server.allow-insecure-public-bind", true);
        assertTrue(optIn.fatalProblems().isEmpty());
        assertFalse(optIn.warnings().isEmpty());

        UmcpSettings broken = settings("server.port", 99999, "security.max-body-bytes", 5, "auth.mode", "nonsense");
        assertEquals(8765, broken.port);
        assertEquals(1_048_576, broken.maxBodyBytes);
        assertEquals("bearer", broken.authMode.id());
        assertTrue(broken.problems().size() >= 3);

        assertFalse(settings("server.base-path", "no-slash").fatalProblems().isEmpty());
        assertFalse(settings("server.trusted-proxies", List.of("not an ip")).fatalProblems().isEmpty());
        assertFalse(settings("auth.mode", "endpoint-secret", "auth.endpoint-mode", "fixed").fatalProblems().isEmpty());
        assertTrue(settings("server.public-url", "https://mc.example.com/mcp").warnings().stream()
                .anyMatch(w -> w.contains("public-url")));
        assertTrue(settings("server.public-url", "http://mc.example.com").warnings().stream()
                .anyMatch(w -> w.contains("HTTPS")));
    }

    // ------------------------------------------------------------------ AI chat settings

    private static ChatSettings chat(Object... kv) {
        return ChatSettings.parse(ConfigSource.ofMap(TestSupport.cfg(kv)), n -> null, new ArrayList<>(),
                new ArrayList<>());
    }

    @Test
    public void thePrefixIsMatchedOnlyAsAWholeWord() {
        ChatSettings c = chat();
        assertEquals("build me a house", c.extractPrompt("@ai build me a house"));
        assertEquals("build", c.extractPrompt("  @AI   build"));
        assertEquals("hi", c.extractPrompt("@ai, hi"));
        assertEquals("hi", c.extractPrompt("@ai: hi"));
        assertEquals("", c.extractPrompt("@ai"));
        assertNull("not a trigger", c.extractPrompt("@airplane is loud"));
        assertNull(c.extractPrompt("hello @ai"));
        assertNull(c.extractPrompt("ai build"));
        assertNull(c.extractPrompt(null));
        assertEquals("do it", chat("chat.prefix", "!bot").extractPrompt("!bot do it"));
    }

    @Test
    public void chatNeverGetsTheConsoleGroupAndKeysComeFromTheEnvironment() {
        List<String> warnings = new ArrayList<>();
        ChatSettings c = ChatSettings.parse(ConfigSource.ofMap(TestSupport.cfg(
                "chat.enabled", true, "chat.allowed-groups", List.of("read", "console", "world"),
                "chat.provider", "claude", "chat.providers.claude.type", "anthropic",
                "chat.providers.claude.model", "some-model", "chat.providers.claude.api-key-env", "MY_KEY")),
                n -> n.equals("MY_KEY") ? "sk-test-secret-value" : null, new ArrayList<>(), warnings);
        assertTrue(c.groupAllowed("read"));
        assertTrue(c.groupAllowed("world"));
        assertFalse("console is never available to chat", c.groupAllowed("console"));
        assertFalse(c.groupAllowed("admin"));
        assertTrue(warnings.stream().anyMatch(w -> w.contains("console")));
        ProviderSettings p = c.activeProvider();
        assertNotNull(p);
        assertTrue(p.hasKey());
        assertEquals("env:MY_KEY", p.keySource());
        assertEquals("https://api.anthropic.com", p.baseUrl());
        assertNull(p.problem(true));
        assertFalse("the key is never printed", p.toString().contains("sk-test-secret-value"));
        assertTrue(p.problem(true) == null && !Json.write(Json.obj("p", p.toString())).contains("secret"));
    }

    @Test
    public void providerProblemsAreExplained() {
        ChatSettings c = chat("chat.providers.a.type", "anthropic", "chat.providers.b.type", "openai-compatible",
                "chat.providers.b.base-url", "http://example.com/v1", "chat.providers.b.model", "m",
                "chat.providers.c.type", "gemini", "chat.providers.c.model", "g", "chat.providers.d.type", "weird");
        assertTrue(c.providers.get("a").problem(true).contains("model"));
        assertTrue(c.providers.get("b").problem(false).contains("https"));
        assertTrue(c.providers.get("c").problem(true).contains("API key"));
        assertNull(c.providers.get("c").problem(false));
        assertTrue(c.providers.get("d").problem(false).contains("unknown provider type"));
    }

    // ------------------------------------------------------------------ redaction

    @Test
    public void secretsAreRemovedFromLogText() {
        String token = "umcp_" + "A".repeat(43);
        String text = "failed for Bearer " + token + " at /mcp/abcdefghijklmnopqrstuvwx/sse";
        String redacted = Redactor.redact(text);
        assertFalse(redacted.contains(token));
        assertFalse(redacted.toLowerCase().contains("bearer " + token.toLowerCase()));
        assertFalse(Redactor.redact("key sk-ant-api03-abcdefghijklmnop1234").contains("abcdefghijklmnop1234"));
        assertFalse(Redactor.redact("AIza" + "SyA1234567890abcdefghijklmnopqrstuv").contains("1234567890abcdefghijkl"));
        assertFalse(Redactor.redact("sk-proj-abcdefghijklmnopqrstuvwxyz012345").contains("abcdefghijklmnopqrstuv"));
    }
}
