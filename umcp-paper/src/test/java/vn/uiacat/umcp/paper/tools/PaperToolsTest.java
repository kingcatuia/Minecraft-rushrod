package vn.uiacat.umcp.paper.tools;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.function.BiFunction;
import org.bukkit.Server;
import org.bukkit.command.CommandSender;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.plugin.Plugin;
import org.junit.Test;
import vn.uiacat.umcp.core.UmcpLogger;
import vn.uiacat.umcp.core.config.ConfigSource;
import vn.uiacat.umcp.core.json.Json;
import vn.uiacat.umcp.core.mcp.Tool;
import vn.uiacat.umcp.core.mcp.ToolContext;
import vn.uiacat.umcp.core.mcp.ToolException;
import vn.uiacat.umcp.core.mcp.ToolRegistry;
import vn.uiacat.umcp.core.mcp.ToolResult;
import vn.uiacat.umcp.core.spi.GameThread;
import vn.uiacat.umcp.paper.PaperSettings;

/**
 * The tools against a stand-in Bukkit server that only records what it is asked to do: what is refused before an
 * approval, and which sender a command is dispatched with. The real server behaviour is checked by
 * {@code scripts/e2e/e2e_paper_server.py}.
 */
public class PaperToolsTest {
    private final List<String> serverCalls = new ArrayList<>();
    private final ConsoleCommandSender console = fake(ConsoleCommandSender.class, (m, a) -> null);
    private final CommandSender capturing = fake(CommandSender.class, (m, a) -> null);

    @SuppressWarnings("unchecked")
    private static <T> T fake(Class<T> type, BiFunction<String, Object[], Object> answer) {
        return (T) Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type}, (proxy, method, args) -> {
            switch (method.getName()) {
                case "equals":
                    return proxy == args[0];
                case "hashCode":
                    return System.identityHashCode(proxy);
                case "toString":
                    return type.getSimpleName();
                default:
                    return answer.apply(method.getName(), args);
            }
        });
    }

    private ToolRegistry tools(boolean captureOutput, String... allowed) {
        Server server = fake(Server.class, (method, args) -> {
            switch (method) {
                case "getConsoleSender":
                    return console;
                case "createCommandSender":
                    serverCalls.add("createCommandSender");
                    return capturing;
                case "dispatchCommand":
                    String who = args[0] == console ? "console" : args[0] == capturing ? "capture" : "?";
                    serverCalls.add(who + ": " + args[1]);
                    return true;
                default:
                    serverCalls.add(method);
                    return null;
            }
        });
        Plugin plugin = fake(Plugin.class, (method, args) -> "getServer".equals(method) ? server : null);
        Map<String, Object> run = new LinkedHashMap<>();
        run.put("allowed", List.of(allowed));
        run.put("capture-output", captureOutput);
        PaperSettings settings = PaperSettings.parse(
                ConfigSource.ofMap(Map.of("tools", Map.of("run-command", run))), new ArrayList<>());
        ToolRegistry registry = new ToolRegistry();
        new PaperTools(plugin, () -> settings).registerAll(registry);
        return registry;
    }

    private static ToolContext context() {
        GameThread inline = new GameThread() {
            @Override
            public <T> CompletableFuture<T> submit(Callable<T> task) {
                try {
                    return CompletableFuture.completedFuture(task.call());
                } catch (Exception e) {
                    return CompletableFuture.failedFuture(e);
                }
            }
        };
        return new ToolContext(inline, 5000, "127.0.0.1", "test", UmcpLogger.silent());
    }

    private static Tool tool(ToolRegistry registry, String name) {
        return registry.find(name).orElseThrow();
    }

    private static String refusal(Tool tool, Map<String, Object> args) throws Exception {
        try {
            tool.precheck(context(), args);
        } catch (ToolException e) {
            return e.getMessage();
        }
        fail(tool.name() + " should refuse " + args);
        return null;
    }

    @Test
    public void runCommandRefusesBeforeApprovalWithoutTouchingTheServer() throws Exception {
        ToolRegistry registry = tools(true, "stop", "op", "say", "setblock", "return");
        Tool run = tool(registry, "run_command");
        for (String cmd : new String[] {"stop", "minecraft:stop", "op Steve", "return run stop", "time set day",
                "setblock 0 0 0 command_block", "say hi\nstop"}) {
            String why = refusal(run, Json.obj("command", cmd));
            assertTrue(why, why.startsWith("Command refused: "));
        }
        run.precheck(context(), Json.obj("command", "say hello"));
        assertEquals("nothing was asked of the server", List.of(), serverCalls);
    }

    @Test
    public void sayIsDispatchedByTheConsoleEvenWhenOutputIsCaptured() throws Exception {
        Tool run = tool(tools(true, "say", "me", "time set"), "run_command");

        ToolResult say = run.call(context(), Json.obj("command", "say hello"));
        assertFalse(say.isError());
        assertEquals(List.of("console: say hello"), serverCalls);

        serverCalls.clear();
        run.call(context(), Json.obj("command", "minecraft:me waves"));
        assertEquals(List.of("console: minecraft:me waves"), serverCalls);

        serverCalls.clear();
        run.call(context(), Json.obj("command", "time set day"));
        assertEquals("other commands still have their output captured",
                List.of("createCommandSender", "capture: time set day"), serverCalls);
    }

    @Test
    public void withoutCaptureEveryCommandIsDispatchedByTheConsole() throws Exception {
        Tool run = tool(tools(false, "say", "time set"), "run_command");
        run.call(context(), Json.obj("command", "say hello"));
        run.call(context(), Json.obj("command", "time set day"));
        assertEquals(List.of("console: say hello", "console: time set day"), serverCalls);
    }

    @Test
    public void staticallyImpossibleCallsAreRefusedBeforeApproval() throws Exception {
        ToolRegistry registry = tools(false);
        assertNotNull(refusal(tool(registry, "set_time"), Json.obj("time", "25000")));
        assertNotNull(refusal(tool(registry, "broadcast_message"),
                Json.obj("message", String.valueOf((char) 0x200B))));
        assertNotNull(refusal(tool(registry, "send_message"),
                Json.obj("player", "Steve", "message", String.valueOf((char) 0xA7) + "a")));
        assertNotNull(refusal(tool(registry, "teleport_player"),
                Json.obj("player", "Steve", "x", 1e9, "y", 64.0, "z", 0.0)));
        assertNotNull(refusal(tool(registry, "give_item"),
                Json.obj("player", "Steve", "item", "stone", "amount", 1000L)));
        assertNotNull(refusal(tool(registry, "fill_blocks"), Json.obj("x1", 0L, "y1", 0L, "z1", 0L, "x2", 100L,
                "y2", 100L, "z2", 100L, "block", "stone")));
        assertEquals("nothing was asked of the server", List.of(), serverCalls);
    }
}
