package vn.uiacat.umcp.paper;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.util.List;
import java.util.Map;
import org.junit.Test;

/** The config test is only as good as its reader, so the reader is tested too. */
public class MiniYamlTest {
    @SuppressWarnings("unchecked")
    private static Map<String, Object> map(Object o) {
        return (Map<String, Object>) o;
    }

    private static void rejected(String yaml, String fragment) {
        try {
            MiniYaml.parse(yaml);
            fail("should have been rejected: " + yaml);
        } catch (MiniYaml.YamlError e) {
            assertTrue("message should mention '" + fragment + "' but was: " + e.getMessage(),
                    e.getMessage().contains(fragment));
        }
    }

    @Test
    public void readsNestedMapsListsAndTypedScalars() {
        Map<String, Object> m = MiniYaml.parse(String.join("\n",
                "language: \"vi\"",
                "server:",
                "  port: 8765",
                "  tls:",
                "    enabled: false",
                "  big: 12345678901",
                "  negative: -5",
                "groups:",
                "  - \"read\"",
                "  - chat",
                "plain: hello world",
                ""));
        assertEquals("vi", m.get("language"));
        assertEquals(8765, map(m.get("server")).get("port"));
        assertEquals(false, map(map(m.get("server")).get("tls")).get("enabled"));
        assertEquals(12345678901L, map(m.get("server")).get("big"));
        assertEquals(-5, map(m.get("server")).get("negative"));
        assertEquals(List.of("read", "chat"), m.get("groups"));
        assertEquals("hello world", m.get("plain"));
    }

    @Test
    public void commentsAreIgnoredExceptInsideQuotes() {
        Map<String, Object> m = MiniYaml.parse(String.join("\n",
                "# whole line",
                "a: 1   # trailing",
                "b: \"x # not a comment\"",
                "c: 'y # nor this'",
                "d: url#fragment",
                "   # indented comment",
                ""));
        assertEquals(1, m.get("a"));
        assertEquals("x # not a comment", m.get("b"));
        assertEquals("y # nor this", m.get("c"));
        assertEquals("url#fragment", m.get("d"));
        assertEquals(4, m.size());
    }

    @Test
    public void quotedStringsKeepTheirContent() {
        Map<String, Object> m = MiniYaml.parse(String.join("\n",
                "prefix: \"@ai\"",
                "empty: \"\"",
                "single: 'it''s'",
                "escaped: \"a \\\"b\\\" c\\\\d\"",
                "colon: \"a: b\"",
                "ipv6: \"::1\"",
                ""));
        assertEquals("@ai", m.get("prefix"));
        assertEquals("", m.get("empty"));
        assertEquals("it's", m.get("single"));
        assertEquals("a \"b\" c\\d", m.get("escaped"));
        assertEquals("a: b", m.get("colon"));
        assertEquals("::1", m.get("ipv6"));
    }

    @Test
    public void flowListsMayContainQuotedItems() {
        Map<String, Object> m = MiniYaml.parse(String.join("\n",
                "proxies: [\"127.0.0.1\", \"::1\"]",
                "none: []",
                "mixed: [a, \"b, c\", 3]",
                ""));
        assertEquals(List.of("127.0.0.1", "::1"), m.get("proxies"));
        assertEquals(List.of(), m.get("none"));
        assertEquals(List.of("a", "b, c", 3), m.get("mixed"));
    }

    @Test
    public void windowsLineEndingsAreAccepted() {
        assertEquals(1, MiniYaml.parse("a: 1\r\nb:\r\n  c: 2\r\n").get("a"));
    }

    @Test
    public void thingsThatMeanSomethingElseInRealYamlAreRefused() {
        rejected("a:\tb\n", "tab");
        rejected("a: 1\na: 2\n", "duplicate");
        rejected("a:\nb: 1\n", "no value");
        rejected("a: yes\n", "quote");
        rejected("a: No\n", "quote");
        rejected("a: on\n", "quote");
        rejected("a: off\n", "quote");
        rejected("a: null\n", "quote");
        rejected("a: ~\n", "quote");
        rejected("a: @ai\n", "start an unquoted value");
        rejected("a: *anchor\n", "start an unquoted value");
        rejected("a: {x: 1}\n", "start an unquoted value");
        rejected("a: b: c\n", "': '");
        rejected("a: \"open\n", "unterminated");
        rejected("a: [1, 2\n", "unterminated");
        rejected("a: [[1], 2]\n", "nested");
        rejected("a: \"x\" y\n", "after the closing quote");
        rejected("a: \"\\u0041\"\n", "escape");
    }

    @Test
    public void badStructureIsRefused() {
        rejected("  a: 1\n", "column 0");
        rejected("a: 1\n  b: 2\n", "indentation");
        rejected("a:\n  - x\n  b: 2\n", "'- value'");
        rejected("- x\n", "must be a map");
        rejected("not a key value\n", "expected 'key: value'");
        rejected("a:\n  - x\n    - y\n", "indentation");
    }

    @Test
    public void anEmptyDocumentIsAnEmptyMap() {
        assertTrue(MiniYaml.parse("").isEmpty());
        assertTrue(MiniYaml.parse("# only a comment\n\n").isEmpty());
    }
}
