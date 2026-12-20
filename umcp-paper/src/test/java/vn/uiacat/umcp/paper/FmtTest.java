package vn.uiacat.umcp.paper;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.Test;

public class FmtTest {
    @Test
    public void durationsReadNaturally() {
        assertEquals("0s", Fmt.duration(Duration.ZERO));
        assertEquals("45s", Fmt.duration(Duration.ofSeconds(45)));
        assertEquals("1m 0s", Fmt.duration(Duration.ofSeconds(60)));
        assertEquals("5m 12s", Fmt.duration(Duration.ofSeconds(312)));
        assertEquals("59m 59s", Fmt.duration(Duration.ofSeconds(3599)));
        assertEquals("1h 0m", Fmt.duration(Duration.ofHours(1)));
        assertEquals("2h 3m", Fmt.duration(Duration.ofMinutes(123)));
        assertEquals("1d 1h", Fmt.duration(Duration.ofHours(25)));
        assertEquals("3d 0h", Fmt.duration(Duration.ofDays(3)));
        assertEquals("a clock that went backwards must not print a minus sign", "0s", Fmt.duration(Duration.ofSeconds(-5)));
        assertEquals("0s", Fmt.duration(null));
    }

    @Test
    public void timesUseTheGivenZoneAndMissingOnesAreADash() {
        Instant t = Instant.parse("2026-12-16T09:05:07Z");
        assertEquals("2026-12-16 09:05:07", Fmt.time(t, ZoneOffset.UTC));
        assertEquals("2026-12-16 16:05:07", Fmt.time(t, ZoneOffset.ofHours(7)));
        assertEquals("-", Fmt.time(null, ZoneOffset.UTC));
        assertEquals("-", Fmt.time(null));
        assertFalse(Fmt.time(t).isBlank());
    }

    @Test
    public void longIdsAreShortened() {
        assertEquals("-", Fmt.shortId(null));
        assertEquals("", Fmt.shortId(""));
        assertEquals("abc", Fmt.shortId("abc"));
        assertEquals("12345678", Fmt.shortId("12345678"));
        assertEquals("12345678…", Fmt.shortId("123456789"));
        assertEquals("deadbeef…", Fmt.shortId("deadbeef-0000-1111-2222-333344445555"));
    }

    @Test
    public void aYamlProblemNeverQuotesTheFile() {
        // This is the shape of a SnakeYAML message: it repeats the offending line, which may hold an API key.
        String message = "while scanning a simple key\n in 'reader', line 12, column 3:\n"
                + "    api-key: sk-SECRETSECRETSECRET1234\n    ^\ncould not find expected ':'\n in 'reader', line 13, column 1:";
        Exception wrapped = new Exception("wrapper", new Exception(message));
        String en = Fmt.yamlProblem(wrapped, "en");
        assertEquals("invalid YAML near line 12, column 3", en);
        assertFalse(en.contains("SECRET"));
        String vi = Fmt.yamlProblem(wrapped, "vi");
        assertTrue(vi, vi.contains("dòng 12") && vi.contains("cột 3"));
        assertFalse(vi.contains("SECRET"));
    }

    @Test
    public void aYamlProblemWithoutAPositionNamesOnlyTheExceptionType() {
        String text = Fmt.yamlProblem(new java.io.FileNotFoundException("/data/plugins/x/config.yml (secret path)"), "en");
        assertEquals("the file cannot be read or is not valid YAML (FileNotFoundException)", text);
        assertEquals("the file cannot be read or is not valid YAML (RuntimeException)",
                Fmt.yamlProblem(new RuntimeException((String) null), "en"));
        assertTrue(Fmt.yamlProblem(null, "en").contains("?"));
    }

    @Test
    public void aDeeplyNestedCauseChainStillEnds() {
        Throwable t = new Exception("end");
        for (int i = 0; i < 100; i++) {
            t = new Exception("level " + i, t);
        }
        assertTrue(Fmt.yamlProblem(t, "en").startsWith("the file cannot be read"));
    }
}
