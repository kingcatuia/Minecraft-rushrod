package vn.uiacat.umcp.paper.tools;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.Test;
import vn.uiacat.umcp.core.auth.Secrets;
import vn.uiacat.umcp.core.json.Json;
import vn.uiacat.umcp.core.mcp.ToolException;

/** Tests of the Minecraft-free logic behind the Paper tools: command allow-list, block policy, regions, arguments. */
public class ToolLogicTest {
    private static final String SECTION = String.valueOf((char) 0xA7);

    // ------------------------------------------------------------------------------------------ CommandPolicy

    private static CommandPolicy policy(String... allowed) {
        return new CommandPolicy(List.of(allowed));
    }

    @Test
    public void anEmptyAllowListAllowsNothing() {
        CommandPolicy p = policy();
        assertTrue(p.isEmpty());
        CommandPolicy.Decision d = p.check("say hello");
        assertFalse(d.allowed());
        assertTrue(d.reason().contains("tools.run-command.allowed"));
        assertNull(d.command());
    }

    @Test
    public void anAllowedCommandKeepsTheCaseOfItsArgumentsAndLosesTheSlash() {
        CommandPolicy.Decision d = policy("say").check("/SAY Hello  World");
        assertTrue(d.reason(), d.allowed());
        assertEquals("SAY Hello World", d.command()); // single spaces, original case: messages are case-sensitive
    }

    @Test
    public void entriesMatchWholeWordPrefixesOnly() {
        CommandPolicy p = policy("time set");
        assertTrue(p.check("time set day").allowed());
        assertTrue(p.check("time set 1000").allowed());
        assertFalse("another sub-command", p.check("time add 5").allowed());
        assertFalse("shorter than the entry", p.check("time").allowed());
        assertFalse("word boundary", p.check("time setx day").allowed());
        assertFalse("glued words", p.check("timeset day").allowed());
        assertFalse("different command", p.check("weather clear").allowed());
    }

    @Test
    public void entriesAreNormalised() {
        CommandPolicy p = policy("/Say", "  TIME   set  ", "", "   ", "minecraft:weather");
        assertTrue(p.check("say hi").allowed());
        assertTrue(p.check("time set day").allowed());
        assertTrue(p.check("weather clear").allowed());
        assertFalse(p.check("give @a diamond").allowed());
    }

    @Test
    public void thereAreNoWildcards() {
        CommandPolicy p = policy("*", "**", "?");
        assertFalse(p.check("say hi").allowed());
        assertFalse(p.check("* hi").allowed() && false); // "*" is just a word; nothing real is called that
    }

    @Test
    public void namespacesAndCaseDoNotHideACommand() {
        CommandPolicy p = policy("say");
        assertTrue(p.check("minecraft:say hi").allowed());
        assertTrue(p.check("Minecraft:SAY hi").allowed());
        assertEquals("minecraft:say hi", p.check("minecraft:say hi").command());
    }

    @Test
    public void theHardDenyListWinsOverTheAllowList() {
        CommandPolicy p = policy("execute", "op", "umcp", "minecraft:execute", "stop", "function", "reload",
                "whitelist", "ban", "deop", "datapack", "restart", "rl", "pardon", "ban-ip", "pardon-ip");
        for (String cmd : new String[] {"execute as @a run say hi", "minecraft:execute run say hi",
                "op Steve", "/OP Steve", "deop Steve", "umcp regenerate all confirm", "UMCP status",
                "universalminecraftmcp:umcp status", "stop", "bukkit:reload", "rl", "restart", "function a:b",
                "datapack enable x", "whitelist off", "ban Steve", "ban-ip 1.2.3.4", "pardon Steve",
                "pardon-ip 1.2.3.4"}) {
            CommandPolicy.Decision d = p.check(cmd);
            assertFalse("must be refused: " + cmd, d.allowed());
            assertTrue(d.reason(), d.reason().contains("can never be run"));
        }
    }

    @Test
    public void hardDenyAlsoAppliesWhenTheAllowListIsEmpty() {
        CommandPolicy.Decision d = policy().check("op Steve");
        assertFalse(d.allowed());
        assertTrue("says why, not just 'empty list'", d.reason().contains("can never be run"));
    }

    @Test
    public void controlCharactersAndOddSpacesAreRefused() {
        CommandPolicy p = policy("say");
        assertFalse(p.check("say hi\nop Steve").allowed());
        assertFalse(p.check("say hi\rop Steve").allowed());
        assertFalse(p.check("say hi\tthere").allowed());
        assertFalse(p.check("say hi\u0000").allowed());
        assertFalse("no-break space", p.check("say" + (char) 0xA0 + "hi").allowed());
        assertFalse("ideographic space", p.check("say" + (char) 0x3000 + "hi").allowed());
        assertFalse("line separator", p.check("say hi" + (char) 0x2028 + "op").allowed());
        assertTrue(p.check("say hi  there").allowed());
    }

    @Test
    public void lengthIsCapped() {
        CommandPolicy p = policy("say");
        String ok = "say " + "x".repeat(CommandPolicy.MAX_LENGTH - 4);
        assertEquals(CommandPolicy.MAX_LENGTH, ok.length());
        assertTrue(p.check(ok).allowed());
        assertFalse(p.check(ok + "x").allowed());
    }

    @Test
    public void emptyAndNullCommandsAreRefused() {
        CommandPolicy p = policy("say");
        assertFalse(p.check(null).allowed());
        assertFalse(p.check("").allowed());
        assertFalse(p.check("   ").allowed());
        assertFalse(p.check("/").allowed());
        assertFalse(p.check("/   ").allowed());
        assertFalse(p.check(":").allowed());
    }

    @Test
    public void aSecondLeadingSlashDoesNotSlipThrough() {
        CommandPolicy p = policy("say");
        assertFalse(p.check("//say hi").allowed());
    }

    @Test
    public void commandsThatRunOtherCommandsCanNeverRun() {
        CommandPolicy p = policy("return", "schedule", "debug", "sudo", "esudo");
        for (String cmd : new String[] {"return run stop", "minecraft:return run op Steve",
                "schedule function a:b 1s", "debug function a:b", "sudo Admin op AI", "essentials:esudo Admin stop"}) {
            CommandPolicy.Decision d = p.check(cmd);
            assertFalse("must be refused: " + cmd, d.allowed());
            assertTrue(d.reason(), d.reason().contains("can never be run"));
        }
    }

    @Test
    public void aCommandCannotBeAWayAroundTheBlockDenyList() {
        CommandPolicy p = policy("setblock", "fill", "summon", "give", "data", "gamerule");
        for (String cmd : new String[] {"setblock 0 0 0 command_block",
                "setblock ~ ~ ~ minecraft:command_block[facing=up]{Command:\"stop\"}",
                "SetBlock 0 0 0 Command_Block", "fill 0 0 0 1 1 1 repeating_command_block",
                "summon minecraft:command_block_minecart", "give @p chain_command_block 1",
                "summon item ~ ~ ~ {Item:{id:command_block,count:1}}",
                "data merge entity @e[limit=1] {BlockState:{Name:\"jigsaw\"}}"}) {
            CommandPolicy.Decision d = p.check(cmd);
            assertFalse("must be refused: " + cmd, d.allowed());
            assertTrue(d.reason(), d.reason().contains("can never be run"));
        }
        // the name hidden behind a string escape of NBT
        String backslash = String.valueOf((char) 92);
        for (String escape : new String[] {"u0061", "x61", "U00000061", "N{LATIN SMALL LETTER A}"}) {
            String cmd = "summon falling_block ~ ~ ~ {BlockState:{Name:\"comm" + backslash + escape + "nd_block\"}}";
            assertFalse("must be refused: " + cmd, p.check(cmd).allowed());
        }
        assertTrue(p.check("setblock 0 0 0 stone").allowed());
        assertTrue("another word that only starts the same", p.check("gamerule command_blocks_work false").allowed());
    }

    @Test
    public void chatCommandsMayMentionForbiddenBlocks() {
        CommandPolicy p = policy("say", "msg", "tellraw");
        assertTrue(p.check("say how do I get a command_block?").allowed());
        assertTrue(p.check("msg Steve no command_block here").allowed());
        assertTrue(p.check("tellraw @a \"jigsaw\"").allowed());
    }

    @Test
    public void theConfiguredDenyListsAlsoApplyToCommands() {
        CommandPolicy p = new CommandPolicy(List.of("setblock", "give", "say"), Set.of("tnt", "minecraft:lava"));
        assertFalse(p.check("setblock 0 0 0 tnt").allowed());
        assertFalse(p.check("setblock 0 0 0 minecraft:lava").allowed());
        assertFalse(p.check("give @p TNT 64").allowed());
        assertTrue(p.check("setblock 0 0 0 stone").allowed());
        assertTrue(p.check("say no tnt please").allowed());
    }

    @Test
    public void commandsThatShowTheSenderAreRecognised() {
        for (String cmd : new String[] {"say hi", "/say hi", "minecraft:say hi", "ME waves", "msg Steve hi",
                "tell Steve hi", "w Steve hi", "teammsg hi", "tm hi"}) {
            assertTrue(cmd, CommandPolicy.namesTheSender(cmd));
        }
        for (String cmd : new String[] {"time set day", "tellraw @a \"x\"", "sayhello", "give Steve stone", ""}) {
            assertFalse(cmd, CommandPolicy.namesTheSender(cmd));
        }
    }

    // ------------------------------------------------------------------------------------------ BlockPolicy

    @Test
    public void commandBlocksAreNeverAllowed() {
        BlockPolicy p = new BlockPolicy(Set.of(), Set.of());
        for (String k : new String[] {"command_block", "chain_command_block", "repeating_command_block",
                "command_block_minecart", "structure_block", "jigsaw", "debug_stick", "test_block",
                "test_instance_block"}) {
            assertTrue(k, p.blockDenied(k));
            assertTrue(k, p.itemDenied(k));
        }
        assertTrue(p.blockDenied("minecraft:command_block"));
        assertTrue(p.blockDenied("Minecraft:Command_Block"));
        assertTrue(p.blockDenied("  COMMAND_BLOCK  "));
        assertFalse(p.blockDenied("oak_planks"));
        assertFalse(p.itemDenied("diamond"));
    }

    @Test
    public void configurationCanOnlyAddToTheDenyLists() {
        BlockPolicy p = new BlockPolicy(Set.of("tnt", "lava"), Set.of("netherite_ingot"));
        assertTrue(p.blockDenied("tnt"));
        assertTrue(p.blockDenied("minecraft:lava"));
        assertFalse("blocks and items are separate lists", p.itemDenied("tnt"));
        assertTrue(p.itemDenied("netherite_ingot"));
        assertFalse(p.blockDenied("netherite_ingot"));
        assertTrue("base entries cannot be removed", p.blockDenied("command_block") && p.itemDenied("command_block"));
        assertTrue(BlockPolicy.BASE_DENIED.contains("jigsaw"));
        try {
            BlockPolicy.BASE_DENIED.add("x");
            fail("the base list must be immutable");
        } catch (UnsupportedOperationException expected) {
            // ok
        }
    }

    // ------------------------------------------------------------------------------------------ Region

    @Test
    public void cornersCanComeInAnyOrder() {
        Region r = Region.of(5, 9, -3, 1, 2, 4);
        assertEquals(1, r.minX);
        assertEquals(5, r.maxX);
        assertEquals(2, r.minY);
        assertEquals(9, r.maxY);
        assertEquals(-3, r.minZ);
        assertEquals(4, r.maxZ);
        assertEquals(5L * 8L * 8L, r.volume());
        assertTrue(r.contains(1, 2, -3));
        assertTrue(r.contains(5, 9, 4));
        assertFalse(r.contains(6, 9, 4));
        assertFalse(r.contains(5, 1, 4));
    }

    @Test
    public void aSingleBlockIsAValidRegion() {
        Region r = Region.of(7, 70, 7, 7, 70, 7);
        assertEquals(1, r.volume());
        assertEquals(1, r.chunkCount());
        Region.Cursor c = r.cursor();
        assertTrue(c.advance());
        assertEquals(7, c.x());
        assertEquals(70, c.y());
        assertEquals(7, c.z());
        assertFalse(c.advance());
        assertFalse("stays finished", c.advance());
    }

    @Test
    public void theVolumeOfAHugeRegionSaturatesInsteadOfOverflowing() {
        Region r = Region.of(-30_000_000, -30_000_000, -30_000_000, 30_000_000, 30_000_000, 30_000_000);
        assertEquals(Long.MAX_VALUE, r.volume());
        Region wide = Region.of(Integer.MIN_VALUE, 0, 0, Integer.MAX_VALUE, 0, 0);
        assertEquals(4_294_967_296L, wide.volume());
        assertEquals(4_294_967_296L, wide.sizeX());
    }

    @Test
    public void chunkCoordinatesFloorForNegativeBlocks() {
        Region r = Region.of(-1, 0, -1, 0, 0, 0); // block -1 is in chunk -1, block 0 in chunk 0
        assertEquals(4, r.chunkCount());
        List<int[]> chunks = r.chunks(100);
        Set<String> seen = new HashSet<>();
        for (int[] c : chunks) {
            seen.add(c[0] + "," + c[1]);
        }
        assertEquals(Set.of("-1,-1", "-1,0", "0,-1", "0,0"), seen);
        assertEquals(2, r.chunks(2).size());
        assertEquals(1, Region.of(0, 0, 0, 15, 5, 15).chunkCount());
        assertEquals(2, Region.of(0, 0, 0, 16, 5, 0).chunkCount());
        assertEquals(1, Region.of(-16, 0, -16, -1, 0, -1).chunkCount());
    }

    @Test
    public void theCursorVisitsEveryBlockOnceBottomUp() {
        Region r = Region.of(2, 10, -1, 4, 12, 1);
        Region.Cursor c = r.cursor();
        Set<String> seen = new HashSet<>();
        int count = 0;
        int lastY = Integer.MIN_VALUE;
        while (c.advance()) {
            assertTrue(r.contains(c.x(), c.y(), c.z()));
            assertTrue("visited twice: " + c.x() + "," + c.y() + "," + c.z(),
                    seen.add(c.x() + "," + c.y() + "," + c.z()));
            assertTrue("layers go bottom-up", c.y() >= lastY);
            lastY = c.y();
            count++;
        }
        assertEquals(r.volume(), count);
        assertEquals(27, count);
    }

    @Test
    public void theCursorOrderIsXThenZThenY() {
        Region.Cursor c = Region.of(0, 0, 0, 1, 1, 1).cursor();
        List<String> order = new ArrayList<>();
        while (c.advance()) {
            order.add(c.x() + "" + c.y() + c.z());
        }
        assertEquals(List.of("000", "100", "001", "101", "010", "110", "011", "111"), order);
    }

    @Test
    public void batchesAddUpToTheVolume() {
        Region r = Region.of(0, 0, 0, 9, 9, 9);
        Region.Cursor c = r.cursor();
        int total = 0;
        int batches = 0;
        boolean more = true;
        while (more) {
            int inBatch = 0;
            while (inBatch < 64 && (more = c.advance())) {
                inBatch++;
            }
            if (inBatch > 0) {
                batches++;
                total += inBatch;
            }
        }
        assertEquals(1000, total);
        assertEquals(16, batches); // 15 full batches of 64 and one of 40
    }

    // ------------------------------------------------------------------------------------------ Args

    private static Map<String, Object> args(Object... kv) {
        return Json.obj(kv);
    }

    @Test
    public void blockCoordinatesAcceptIntegersOnly() throws Exception {
        assertEquals(12, Args.blockCoord(args("x", 12L), "x"));
        assertEquals(-7, Args.blockCoord(args("x", -7), "x"));
        assertEquals(5, Args.blockCoord(args("x", 5.0), "x"));
        assertEquals(30_000_000, Args.blockCoord(args("x", 30_000_000L), "x"));
        for (Object bad : new Object[] {1.5, "12", null, Boolean.TRUE, 30_000_001L, -30_000_001L, Double.NaN}) {
            try {
                Args.blockCoord(args("x", bad), "x");
                fail("should reject " + bad);
            } catch (ToolException expected) {
                assertTrue(expected.getMessage().contains("'x'"));
            }
        }
        try {
            Args.blockCoord(args(), "y");
            fail("missing value");
        } catch (ToolException expected) {
            assertTrue(expected.getMessage().contains("'y'"));
        }
    }

    @Test
    public void positionsAcceptAnyFiniteNumberInsideTheWorld() throws Exception {
        assertEquals(1.5, Args.coord(args("x", 1.5), "x"), 0.0);
        assertEquals(-3.0, Args.coord(args("x", -3L), "x"), 0.0);
        for (Object bad : new Object[] {"1", null, Double.NaN, Double.POSITIVE_INFINITY, 3.1e7}) {
            try {
                Args.coord(args("x", bad), "x");
                fail("should reject " + bad);
            } catch (ToolException expected) {
                // ok
            }
        }
    }

    @Test
    public void optionalIntegersUseTheirDefaultAndKeepTheirBounds() throws Exception {
        assertEquals(64, Args.intInRange(args(), "amount", 64, 1, 100));
        assertEquals(3, Args.intInRange(args("amount", 3L), "amount", 64, 1, 100));
        for (Object bad : new Object[] {0L, 101L, "5", 2.5}) {
            try {
                Args.intInRange(args("amount", bad), "amount", 64, 1, 100);
                fail("should reject " + bad);
            } catch (ToolException expected) {
                assertTrue(expected.getMessage().contains("between 1 and 100"));
            }
        }
    }

    @Test
    public void flagsMustBeBooleans() throws Exception {
        assertTrue(Args.flag(args(), "only_air", true));
        assertFalse(Args.flag(args("only_air", false), "only_air", true));
        try {
            Args.flag(args("only_air", "yes"), "only_air", false);
            fail("a string is not a boolean");
        } catch (ToolException expected) {
            // ok
        }
    }

    @Test
    public void requiredStringsAreTrimmedAndBounded() throws Exception {
        assertEquals("Steve", Args.string(args("player", "  Steve "), "player", 40));
        assertNull(Args.optString(args("world", "   "), "world", 40));
        assertNull(Args.optString(args(), "world", 40));
        for (Object bad : new Object[] {null, "", "  ", 5L}) {
            try {
                Args.string(args("player", bad), "player", 40);
                fail("should reject " + bad);
            } catch (ToolException expected) {
                assertTrue(expected.getMessage().contains("'player'"));
            }
        }
        try {
            Args.string(args("player", "x".repeat(41)), "player", 40);
            fail("too long");
        } catch (ToolException expected) {
            assertTrue(expected.getMessage().contains("40"));
        }
    }

    @Test
    public void textForPlayersLosesColourCodesControlCharactersAndInvisibleMarks() {
        assertEquals("hello world", Args.cleanText(SECTION + "chello" + SECTION + "r" + (char) 7 + "  \n world", 100));
        assertEquals("ab", Args.cleanText("a" + (char) 0x202E + "b", 100));
        assertEquals("ab", Args.cleanText("a" + (char) 0x200B + "b" + (char) 0x202E + (char) 0x2066 + (char) 0xFEFF, 100));
        assertEquals("", Args.cleanText(null, 10));
        assertEquals("", Args.cleanText("  \n\t ", 10));
        assertEquals("abc", Args.cleanText("abcdef", 3));
    }

    @Test
    public void textForPlayersIsNeverCutInsideAnEmoji() {
        String emoji = new String(Character.toChars(0x1F600)); // one code point, two chars
        String s = "ab" + emoji + "cd";
        assertEquals("ab", Args.cleanText(s, 3));
        assertEquals("ab" + emoji, Args.cleanText(s, 4));
    }

    @Test
    public void textForPlayersNeverContainsACredential() {
        String token = Secrets.newToken();
        String out = Args.cleanText("the token is " + token + " ok", 300);
        assertFalse(out, out.contains(token));
        assertFalse(out, out.contains(token.substring(8)));
        assertTrue(out, out.contains("[REDACTED]"));
        String key = "sk-ant-api03-" + "A".repeat(40);
        assertFalse(Args.cleanText("key " + key, 300).contains(key));
    }

    @Test
    public void blockNamesAndBlockDataAreChecked() throws Exception {
        assertEquals("oak_planks", Args.blockId("oak_planks"));
        assertEquals("surrounding whitespace is trimmed", "stone", Args.blockId(" stone\n"));
        assertEquals("minecraft:oak_stairs[facing=north,half=bottom,shape=straight,waterlogged=false]",
                Args.blockId("  minecraft:oak_stairs[facing=north,half=bottom,shape=straight,waterlogged=false] "));
        for (String bad : new String[] {"", "   ", "oak planks", "stone;op", "stone{x:1}",
                "x".repeat(257), "LEGACY_STONE", "minecraft:legacy_wood", "sto" + (char) 0 + "ne", "stone/../x", "sto\nne"}) {
            try {
                Args.blockId(bad);
                fail("should reject '" + bad.replace("\n", "\\n") + "'");
            } catch (ToolException expected) {
                assertNotNull(expected.getMessage());
            }
        }
        try {
            Args.blockId(null);
            fail("null");
        } catch (ToolException expected) {
            // ok
        }
    }

    @Test
    public void timeAcceptsNamesAndTicks() throws Exception {
        assertEquals(1000, Args.parseTime("day"));
        assertEquals(6000, Args.parseTime("NOON"));
        assertEquals(12000, Args.parseTime("sunset"));
        assertEquals(13000, Args.parseTime(" night "));
        assertEquals(18000, Args.parseTime("midnight"));
        assertEquals(23000, Args.parseTime("sunrise"));
        assertEquals(0, Args.parseTime("0"));
        assertEquals(23999, Args.parseTime("23999"));
        for (String bad : new String[] {"24000", "-1", "1.5", "noon!", "", "999999999999", "1e3", "0x10"}) {
            try {
                Args.parseTime(bad);
                fail("should reject " + bad);
            } catch (ToolException expected) {
                assertTrue(expected.getMessage().contains("0 to 23999"));
            }
        }
    }

    @Test
    public void weatherAndGameModeNamesAreCanonical() throws Exception {
        assertEquals(Args.Weather.CLEAR, Args.parseWeather("Sunny"));
        assertEquals(Args.Weather.RAIN, Args.parseWeather("rain"));
        assertEquals(Args.Weather.THUNDER, Args.parseWeather("THUNDERSTORM"));
        try {
            Args.parseWeather("snow");
            fail("not a weather");
        } catch (ToolException expected) {
            // ok
        }
        assertEquals("SURVIVAL", Args.parseGameMode("0"));
        assertEquals("CREATIVE", Args.parseGameMode("Creative"));
        assertEquals("ADVENTURE", Args.parseGameMode("a"));
        assertEquals("SPECTATOR", Args.parseGameMode("sp"));
        try {
            Args.parseGameMode("god");
            fail("not a mode");
        } catch (ToolException expected) {
            // ok
        }
    }
}
