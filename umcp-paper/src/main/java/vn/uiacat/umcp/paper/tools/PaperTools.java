package vn.uiacat.umcp.paper.tools;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.data.BlockData;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;
import vn.uiacat.umcp.core.Text;
import vn.uiacat.umcp.core.json.Json;
import vn.uiacat.umcp.core.mcp.AiExecution;
import vn.uiacat.umcp.core.mcp.ToolContext;
import vn.uiacat.umcp.core.mcp.ToolException;
import vn.uiacat.umcp.core.mcp.ToolRegistry;
import vn.uiacat.umcp.core.mcp.ToolResult;
import vn.uiacat.umcp.core.mcp.Tools;
import vn.uiacat.umcp.paper.PaperSettings;

/**
 * The Minecraft tools AI clients (and the in-game AI chat) can call. Every one of them reads or changes the real
 * server through the Bukkit/Paper API; nothing is simulated.
 *
 * <p>Threading: a tool's handler runs on a worker thread and touches the game only inside
 * {@link ToolContext#onGameThread}. {@code fill_blocks} does its work in per-tick batches so a large region cannot
 * stall the server, and teleports wait for Paper's asynchronous teleport on the worker thread.
 *
 * <p>Limits worth knowing: block tools never load chunks (they refuse unloaded ones), they bypass region-protection
 * plugins (they do not act as a player), and they cannot place or hand out command blocks and similar items.
 */
public final class PaperTools {
    private static final int MAX_MESSAGE_CHARS = 256;
    private static final int COORD_LIMIT = 30_000_000;
    private static final long FILL_DEADLINE_MS = 60_000L;

    private final Plugin plugin;
    private final Server server;
    private final Supplier<PaperSettings> settings;

    private volatile PaperSettings policiesFor;
    private volatile BlockPolicy blockPolicy;
    private volatile CommandPolicy commandPolicy;

    public PaperTools(Plugin plugin, Supplier<PaperSettings> settings) {
        this.plugin = plugin;
        this.server = plugin.getServer();
        this.settings = settings;
    }

    /** Registers every tool. Which of them AI clients may actually use is decided by {@code tools.groups}. */
    public void registerAll(ToolRegistry registry) {
        registry.register(serverInfo());
        registry.register(listPlayers());
        registry.register(getPlayerInfo());
        registry.register(listWorlds());
        registry.register(getBlock());
        registry.register(getHighestBlock());
        registry.register(scanArea());
        registry.register(listPlugins());
        registry.register(broadcastMessage());
        registry.register(sendMessage());
        registry.register(teleportPlayer());
        registry.register(kickPlayer());
        registry.register(setGameMode());
        registry.register(giveItem());
        registry.register(setTime());
        registry.register(setWeather());
        registry.register(setBlock());
        registry.register(fillBlocks());
        registry.register(runCommand());
    }

    // ================================================================================================== read

    private vn.uiacat.umcp.core.mcp.Tool serverInfo() {
        return Tools.define("server_info")
                .title("Server information")
                .description("Returns the server software and Minecraft version, how many players are online, the "
                        + "recent TPS (1, 5 and 15 minute averages; 20 is perfect) and the average tick time in ms.")
                .group("read")
                .readOnly()
                .handler((ctx, args) -> ToolResult.data(ctx.onGameThread(() -> {
                    Map<String, Object> m = Json.obj();
                    m.put("name", server.getName());
                    m.put("version", server.getVersion());
                    m.put("minecraft_version", server.getMinecraftVersion());
                    m.put("bukkit_version", server.getBukkitVersion());
                    m.put("online_players", (long) server.getOnlinePlayers().size());
                    m.put("max_players", (long) server.getMaxPlayers());
                    double[] tps = server.getTPS();
                    List<Object> list = new ArrayList<>();
                    for (double v : tps) {
                        list.add(round(v));
                    }
                    m.put("tps_1m_5m_15m", list);
                    m.put("average_tick_ms", round(server.getAverageTickTime()));
                    m.put("worlds", (long) server.getWorlds().size());
                    m.put("plugins", (long) server.getPluginManager().getPlugins().length);
                    return m;
                })))
                .build();
    }

    private vn.uiacat.umcp.core.mcp.Tool listPlayers() {
        return Tools.define("list_players")
                .title("List online players")
                .description("Lists the players who are online right now with their world, block position, game mode "
                        + "and ping. The list is capped (see 'truncated').")
                .group("read")
                .readOnly()
                .handler((ctx, args) -> {
                    int max = settings.get().maxListEntries;
                    return ToolResult.data(ctx.onGameThread(() -> {
                        List<Object> rows = new ArrayList<>();
                        boolean truncated = false;
                        for (Player p : server.getOnlinePlayers()) {
                            if (rows.size() >= max) {
                                truncated = true;
                                break;
                            }
                            Map<String, Object> row = Json.obj("name", p.getName(), "uuid", p.getUniqueId().toString());
                            putLocation(row, p.getLocation());
                            row.put("game_mode", p.getGameMode().name());
                            row.put("ping_ms", (long) p.getPing());
                            rows.add(row);
                        }
                        return Json.obj("online", (long) server.getOnlinePlayers().size(), "players", rows,
                                "truncated", truncated);
                    }));
                })
                .build();
    }

    private vn.uiacat.umcp.core.mcp.Tool getPlayerInfo() {
        return Tools.define("get_player_info")
                .title("Player details")
                .description("Details of one online player: position and facing, health, food, level, game mode and "
                        + "the item in the main hand.")
                .group("read")
                .readOnly()
                .schema(Tools.schema().string("player", "Exact player name.", true, 1, 64).build())
                .handler((ctx, args) -> {
                    String name = Args.string(args, "player", 64);
                    return ToolResult.data(ctx.onGameThread(() -> {
                        Player p = player(name);
                        Map<String, Object> m = Json.obj("name", p.getName(), "uuid", p.getUniqueId().toString());
                        Location l = p.getLocation();
                        putLocation(m, l);
                        m.put("yaw", round(l.getYaw()));
                        m.put("pitch", round(l.getPitch()));
                        m.put("game_mode", p.getGameMode().name());
                        m.put("health", round(p.getHealth()));
                        m.put("food_level", (long) p.getFoodLevel());
                        m.put("level", (long) p.getLevel());
                        m.put("ping_ms", (long) p.getPing());
                        ItemStack hand = p.getInventory().getItemInMainHand();
                        m.put("main_hand", hand == null || hand.getType().isAir() ? "empty"
                                : hand.getType().getKey() + " x" + hand.getAmount());
                        return m;
                    }));
                })
                .build();
    }

    private vn.uiacat.umcp.core.mcp.Tool listWorlds() {
        return Tools.define("list_worlds")
                .title("List worlds")
                .description("Lists the loaded worlds: environment, time of day, weather, difficulty, spawn point, "
                        + "player count and the buildable height range.")
                .group("read")
                .readOnly()
                .handler((ctx, args) -> ToolResult.data(ctx.onGameThread(() -> {
                    List<Object> rows = new ArrayList<>();
                    for (World w : server.getWorlds()) {
                        Location s = w.getSpawnLocation();
                        rows.add(Json.obj("name", w.getName(), "environment", w.getEnvironment().name(),
                                "time", w.getTime(), "raining", w.hasStorm(), "thundering", w.isThundering(),
                                "difficulty", w.getDifficulty().name(), "players", (long) w.getPlayers().size(),
                                "spawn", Json.obj("x", (long) s.getBlockX(), "y", (long) s.getBlockY(),
                                        "z", (long) s.getBlockZ()),
                                "min_y", (long) w.getMinHeight(), "max_y", (long) (w.getMaxHeight() - 1)));
                    }
                    return Json.obj("worlds", rows);
                })))
                .build();
    }

    private vn.uiacat.umcp.core.mcp.Tool getBlock() {
        return Tools.define("get_block")
                .title("Read a block")
                .description("Returns the block at a position: its type and full block data (for example the "
                        + "direction of stairs). The chunk must already be loaded; tools never load chunks.")
                .group("read")
                .readOnly()
                .schema(Tools.schema()
                        .string("world", "World name. Defaults to the main world.", false, 1, 64)
                        .integer("x", "Block X.", true, (long) -COORD_LIMIT, (long) COORD_LIMIT)
                        .integer("y", "Block Y.", true, -2048L, 2048L)
                        .integer("z", "Block Z.", true, (long) -COORD_LIMIT, (long) COORD_LIMIT)
                        .build())
                .handler((ctx, args) -> {
                    String worldName = Args.optString(args, "world", 64);
                    int x = Args.blockCoord(args, "x");
                    int y = Args.blockCoord(args, "y");
                    int z = Args.blockCoord(args, "z");
                    return ToolResult.data(ctx.onGameThread(() -> {
                        World w = world(worldName);
                        requireLoaded(w, x, y, z);
                        Block b = w.getBlockAt(x, y, z);
                        return Json.obj("world", w.getName(), "x", (long) x, "y", (long) y, "z", (long) z,
                                "type", b.getType().getKey().toString(), "block_data", b.getBlockData().getAsString());
                    }));
                })
                .build();
    }

    private vn.uiacat.umcp.core.mcp.Tool getHighestBlock() {
        return Tools.define("get_highest_block")
                .title("Find the surface")
                .description("Finds the highest non-air block in a column and tells what it is (it may be leaves, "
                        + "water or a building, not only ground). Use it to choose a Y before building or teleporting. "
                        + "The chunk must already be loaded.")
                .group("read")
                .readOnly()
                .schema(Tools.schema()
                        .string("world", "World name. Defaults to the main world.", false, 1, 64)
                        .integer("x", "Block X.", true, (long) -COORD_LIMIT, (long) COORD_LIMIT)
                        .integer("z", "Block Z.", true, (long) -COORD_LIMIT, (long) COORD_LIMIT)
                        .build())
                .handler((ctx, args) -> {
                    String worldName = Args.optString(args, "world", 64);
                    int x = Args.blockCoord(args, "x");
                    int z = Args.blockCoord(args, "z");
                    return ToolResult.data(ctx.onGameThread(() -> {
                        World w = world(worldName);
                        if (!w.isChunkLoaded(x >> 4, z >> 4)) {
                            throw new ToolException(notLoaded(x, z));
                        }
                        int y = w.getHighestBlockYAt(x, z);
                        Block b = w.getBlockAt(x, y, z);
                        return Json.obj("world", w.getName(), "x", (long) x, "z", (long) z, "highest_y", (long) y,
                                "type", b.getType().getKey().toString(), "block_data", b.getBlockData().getAsString());
                    }));
                })
                .build();
    }

    private vn.uiacat.umcp.core.mcp.Tool scanArea() {
        return Tools.define("scan_area")
                .title("Scan the area around a point")
                .description("Counts the block types in a cube around a position, most common first. Good for "
                        + "'what is around here' questions. Only loaded chunks are counted; blocks in unloaded "
                        + "chunks are reported separately. The radius is capped by the server's configuration.")
                .group("read")
                .readOnly()
                .schema(Tools.schema()
                        .string("world", "World name. Defaults to the main world.", false, 1, 64)
                        .integer("x", "Center block X.", true, (long) -COORD_LIMIT, (long) COORD_LIMIT)
                        .integer("y", "Center block Y.", true, -2048L, 2048L)
                        .integer("z", "Center block Z.", true, (long) -COORD_LIMIT, (long) COORD_LIMIT)
                        .integer("radius", "Half the cube's edge in blocks (default 4).", false, 1L, 16L)
                        .build())
                .handler((ctx, args) -> {
                    String worldName = Args.optString(args, "world", 64);
                    int cx = Args.blockCoord(args, "x");
                    int cy = Args.blockCoord(args, "y");
                    int cz = Args.blockCoord(args, "z");
                    int max = settings.get().scanMaxRadius;
                    int radius = Args.intInRange(args, "radius", Math.min(4, max), 1, max);
                    return ToolResult.data(ctx.onGameThread(() -> {
                        World w = world(worldName);
                        if (!w.isChunkLoaded(cx >> 4, cz >> 4)) {
                            throw new ToolException(notLoaded(cx, cz));
                        }
                        int minY = Math.max(w.getMinHeight(), cy - radius);
                        int maxY = Math.min(w.getMaxHeight() - 1, cy + radius);
                        Map<String, Integer> counts = new HashMap<>();
                        long scanned = 0;
                        long unloaded = 0;
                        for (int x = cx - radius; x <= cx + radius; x++) {
                            for (int z = cz - radius; z <= cz + radius; z++) {
                                if (!w.isChunkLoaded(x >> 4, z >> 4)) {
                                    unloaded += (long) maxY - minY + 1;
                                    continue;
                                }
                                for (int y = minY; y <= maxY; y++) {
                                    counts.merge(w.getBlockAt(x, y, z).getType().getKey().toString(), 1, Integer::sum);
                                    scanned++;
                                }
                            }
                        }
                        List<Map.Entry<String, Integer>> sorted = new ArrayList<>(counts.entrySet());
                        sorted.sort((a, b) -> b.getValue() != a.getValue().intValue()
                                ? Integer.compare(b.getValue(), a.getValue()) : a.getKey().compareTo(b.getKey()));
                        Map<String, Object> blocks = Json.obj();
                        long other = 0;
                        int shown = 0;
                        for (Map.Entry<String, Integer> e : sorted) {
                            if (shown < 40) {
                                blocks.put(e.getKey(), (long) e.getValue());
                                shown++;
                            } else {
                                other += e.getValue();
                            }
                        }
                        if (other > 0) {
                            blocks.put("(other types)", other);
                        }
                        int top = w.getHighestBlockYAt(cx, cz);
                        return Json.obj("world", w.getName(), "center", Json.obj("x", (long) cx, "y", (long) cy,
                                        "z", (long) cz), "radius", (long) radius, "blocks_scanned", scanned,
                                "blocks_in_unloaded_chunks", unloaded, "highest_block_y_at_center", (long) top,
                                "counts", blocks);
                    }));
                })
                .build();
    }

    // ================================================================================================== admin

    private vn.uiacat.umcp.core.mcp.Tool listPlugins() {
        return Tools.define("list_plugins")
                .title("List plugins")
                .description("Lists the installed plugins with their versions and whether they are enabled.")
                .group("admin")
                .readOnly()
                .handler((ctx, args) -> ToolResult.data(ctx.onGameThread(() -> {
                    List<Object> rows = new ArrayList<>();
                    for (Plugin p : server.getPluginManager().getPlugins()) {
                        rows.add(Json.obj("name", p.getPluginMeta().getName(), "version",
                                p.getPluginMeta().getVersion(), "enabled", p.isEnabled()));
                    }
                    return Json.obj("plugins", rows);
                })))
                .build();
    }

    // ================================================================================================== chat

    private vn.uiacat.umcp.core.mcp.Tool broadcastMessage() {
        return Tools.define("broadcast_message")
                .title("Broadcast a message")
                .description("Sends a chat message to everyone on the server. It is shown with an [AI] label. "
                        + "Colour codes and line breaks are removed; at most " + MAX_MESSAGE_CHARS + " characters.")
                .group("chat")
                .write(false, false)
                .schema(Tools.schema().string("message", "The text to broadcast.", true, 1, 1000).build())
                .precheck((ctx, args) -> message(args))
                .handler((ctx, args) -> {
                    String text = message(args);
                    return ToolResult.data(ctx.onGameThread(() -> {
                        // Server#broadcast counts the console among its recipients (a real run reported 4 with 3
                        // players online). The tool reports the players who get the line, picked the same way
                        // Bukkit picks them: subscribed to the broadcast channel and holding its permission.
                        long players = server.getPluginManager().getPermissionSubscriptions(
                                        Server.BROADCAST_CHANNEL_USERS).stream()
                                .filter(p -> p instanceof Player && p.hasPermission(Server.BROADCAST_CHANNEL_USERS))
                                .count();
                        server.broadcast(aiLine(text));
                        return Json.obj("delivered_to", players, "message", text);
                    }));
                })
                .build();
    }

    private vn.uiacat.umcp.core.mcp.Tool sendMessage() {
        return Tools.define("send_message")
                .title("Message one player")
                .description("Sends a private chat message to one online player. It is shown with an [AI] label.")
                .group("chat")
                .write(false, false)
                .schema(Tools.schema()
                        .string("player", "Exact player name.", true, 1, 64)
                        .string("message", "The text to send.", true, 1, 1000)
                        .build())
                .precheck((ctx, args) -> message(args))
                .handler((ctx, args) -> {
                    String name = Args.string(args, "player", 64);
                    String text = message(args);
                    return ToolResult.data(ctx.onGameThread(() -> {
                        Player p = player(name);
                        p.sendMessage(aiLine(text));
                        return Json.obj("sent_to", p.getName(), "message", text);
                    }));
                })
                .build();
    }

    // ================================================================================================== player

    private vn.uiacat.umcp.core.mcp.Tool teleportPlayer() {
        return Tools.define("teleport_player")
                .title("Teleport a player")
                .description("Teleports an online player to coordinates. 'world' defaults to the player's current "
                        + "world. With safe=true (the default) the move is refused if the destination chunk is loaded "
                        + "and the target position is inside solid blocks; use get_highest_block to pick a good Y.")
                .group("player")
                .write(false, true)
                .schema(Tools.schema()
                        .string("player", "Exact player name.", true, 1, 64)
                        .number("x", "Target X.", true)
                        .number("y", "Target Y (feet).", true)
                        .number("z", "Target Z.", true)
                        .string("world", "Target world. Defaults to the player's world.", false, 1, 64)
                        .bool("safe", "Refuse a destination inside solid blocks (default true).", false)
                        .build())
                .precheck((ctx, args) -> {
                    Args.coord(args, "x");
                    Args.coord(args, "y");
                    Args.coord(args, "z");
                })
                .handler((ctx, args) -> {
                    String name = Args.string(args, "player", 64);
                    double x = Args.coord(args, "x");
                    double y = Args.coord(args, "y");
                    double z = Args.coord(args, "z");
                    String worldName = Args.optString(args, "world", 64);
                    boolean safe = Args.flag(args, "safe", true);
                    // Starts the teleport on the main thread; the (possibly chunk-loading) move is awaited here.
                    CompletableFuture<Boolean> moving = ctx.onGameThread(() -> {
                        Player p = player(name);
                        World w = worldName == null ? p.getWorld() : world(worldName);
                        if (y < w.getMinHeight() || y > w.getMaxHeight()) {
                            throw new ToolException("y is outside the height range of world '" + w.getName() + "' ("
                                    + w.getMinHeight() + " to " + w.getMaxHeight() + ").");
                        }
                        int bx = (int) Math.floor(x);
                        int by = (int) Math.floor(y);
                        int bz = (int) Math.floor(z);
                        if (safe && w.isChunkLoaded(bx >> 4, bz >> 4)) {
                            boolean feetFree = w.getBlockAt(bx, by, bz).isPassable();
                            boolean headFree = by + 1 >= w.getMaxHeight() || w.getBlockAt(bx, by + 1, bz).isPassable();
                            if (!feetFree || !headFree) {
                                throw new ToolException("The destination is inside solid blocks. Choose another Y "
                                        + "(see get_highest_block) or pass safe=false.");
                            }
                        }
                        Location from = p.getLocation();
                        return p.teleportAsync(new Location(w, x, y, z, from.getYaw(), from.getPitch()));
                    });
                    boolean ok;
                    try {
                        ok = moving.get(ctx.timeoutMs(), TimeUnit.MILLISECONDS);
                    } catch (TimeoutException e) {
                        throw new ToolException("The teleport did not finish within " + ctx.timeoutMs()
                                + " ms; it may still complete.");
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        throw new ToolException("The request was interrupted.");
                    } catch (ExecutionException e) {
                        throw new ToolException("The teleport failed.");
                    }
                    if (!ok) {
                        throw new ToolException("The server refused or cancelled the teleport.");
                    }
                    return ToolResult.data(Json.obj("player", name, "teleported", true, "x", x, "y", y, "z", z));
                })
                .build();
    }

    private vn.uiacat.umcp.core.mcp.Tool kickPlayer() {
        return Tools.define("kick_player")
                .title("Kick a player")
                .description("Disconnects an online player with an optional reason. Operators and players with the "
                        + "umcp.admin permission cannot be kicked through this tool.")
                .group("player")
                .write(true, false)
                .schema(Tools.schema()
                        .string("player", "Exact player name.", true, 1, 64)
                        .string("reason", "Shown to the player (optional).", false, 1, 200)
                        .build())
                .handler((ctx, args) -> {
                    String name = Args.string(args, "player", 64);
                    String raw = Args.optString(args, "reason", 200);
                    String reason = raw == null ? "Disconnected by the server." : Args.cleanText(raw, 100);
                    return ToolResult.data(ctx.onGameThread(() -> {
                        Player p = player(name);
                        if (p.isOp() || p.hasPermission("umcp.admin")) {
                            throw new ToolException("Refusing to kick an operator or admin.");
                        }
                        p.kick(Component.text(reason));
                        return Json.obj("kicked", p.getName(), "reason", reason);
                    }));
                })
                .build();
    }

    private vn.uiacat.umcp.core.mcp.Tool setGameMode() {
        return Tools.define("set_gamemode")
                .title("Change game mode")
                .description("Sets a player's game mode: survival, creative, adventure or spectator.")
                .group("player")
                .write(false, true)
                .schema(Tools.schema()
                        .string("player", "Exact player name.", true, 1, 64)
                        .enumeration("mode", "The new game mode.", true, "survival", "creative", "adventure",
                                "spectator")
                        .build())
                .handler((ctx, args) -> {
                    String name = Args.string(args, "player", 64);
                    String mode = Args.parseGameMode(Args.string(args, "mode", 20));
                    return ToolResult.data(ctx.onGameThread(() -> {
                        Player p = player(name);
                        GameMode before = p.getGameMode();
                        p.setGameMode(GameMode.valueOf(mode));
                        return Json.obj("player", p.getName(), "previous", before.name(), "game_mode", mode);
                    }));
                })
                .build();
    }

    private vn.uiacat.umcp.core.mcp.Tool giveItem() {
        return Tools.define("give_item")
                .title("Give items")
                .description("Puts items into an online player's inventory. Items that do not fit are not given "
                        + "(nothing is dropped). Command blocks and similar operator items are refused. The amount "
                        + "is capped by the server's configuration.")
                .group("player")
                .write(false, false)
                .schema(Tools.schema()
                        .string("player", "Exact player name.", true, 1, 64)
                        .string("item", "Item name such as diamond_pickaxe or minecraft:bread.", true, 1, 100)
                        .integer("amount", "How many (default 1).", false, 1L, 2304L)
                        .build())
                .precheck((ctx, args) -> {
                    String item = Args.blockId(Args.string(args, "item", 100));
                    PaperSettings s = settings.get();
                    Args.intInRange(args, "amount", 1, 1, s.giveMaxAmount);
                    BlockPolicy policy = blockPolicy(s);
                    ctx.onGameThread(() -> givableItem(item, policy));
                })
                .handler((ctx, args) -> {
                    String name = Args.string(args, "player", 64);
                    String item = Args.blockId(Args.string(args, "item", 100));
                    PaperSettings s = settings.get();
                    int amount = Args.intInRange(args, "amount", 1, 1, s.giveMaxAmount);
                    BlockPolicy policy = blockPolicy(s);
                    return ToolResult.data(ctx.onGameThread(() -> {
                        Player p = player(name);
                        Material material = givableItem(item, policy);
                        String key = material.getKey().toString();
                        Map<Integer, ItemStack> leftover = p.getInventory().addItem(new ItemStack(material, amount));
                        int notGiven = 0;
                        for (ItemStack rest : leftover.values()) {
                            notGiven += rest.getAmount();
                        }
                        if (notGiven >= amount) {
                            throw new ToolException(p.getName() + "'s inventory is full; nothing was given.");
                        }
                        return Json.obj("player", p.getName(), "item", key, "given", (long) (amount - notGiven),
                                "not_given_inventory_full", (long) notGiven);
                    }));
                })
                .build();
    }

    // ================================================================================================== world

    private vn.uiacat.umcp.core.mcp.Tool setTime() {
        return Tools.define("set_time")
                .title("Set the time of day")
                .description("Sets a world's time of day: day, noon, sunset, night, midnight, sunrise, or a tick "
                        + "number from 0 to 23999.")
                .group("world")
                .write(false, true)
                .schema(Tools.schema()
                        .string("time", "day, noon, sunset, night, midnight, sunrise or 0-23999.", true, 1, 20)
                        .string("world", "World name. Defaults to the main world.", false, 1, 64)
                        .build())
                .precheck((ctx, args) -> Args.parseTime(Args.string(args, "time", 20)))
                .handler((ctx, args) -> {
                    long ticks = Args.parseTime(Args.string(args, "time", 20));
                    String worldName = Args.optString(args, "world", 64);
                    return ToolResult.data(ctx.onGameThread(() -> {
                        World w = world(worldName);
                        long before = w.getTime();
                        w.setTime(ticks);
                        return Json.obj("world", w.getName(), "previous_time", before, "time", ticks);
                    }));
                })
                .build();
    }

    private vn.uiacat.umcp.core.mcp.Tool setWeather() {
        return Tools.define("set_weather")
                .title("Set the weather")
                .description("Sets a world's weather to clear, rain or thunder. The optional duration applies to "
                        + "rain and thunder; without it the server picks one.")
                .group("world")
                .write(false, true)
                .schema(Tools.schema()
                        .enumeration("weather", "The weather to set.", true, "clear", "rain", "thunder")
                        .integer("duration_seconds", "How long rain or thunder lasts.", false, 1L, 86400L)
                        .string("world", "World name. Defaults to the main world.", false, 1, 64)
                        .build())
                .handler((ctx, args) -> {
                    Args.Weather weather = Args.parseWeather(Args.string(args, "weather", 20));
                    int seconds = Args.intInRange(args, "duration_seconds", 0, 0, 86400);
                    String worldName = Args.optString(args, "world", 64);
                    return ToolResult.data(ctx.onGameThread(() -> {
                        World w = world(worldName);
                        switch (weather) {
                            case CLEAR:
                                w.setStorm(false);
                                w.setThundering(false);
                                break;
                            case RAIN:
                                w.setStorm(true);
                                w.setThundering(false);
                                if (seconds > 0) {
                                    w.setWeatherDuration(seconds * 20);
                                }
                                break;
                            default:
                                w.setStorm(true);
                                w.setThundering(true);
                                if (seconds > 0) {
                                    w.setWeatherDuration(seconds * 20);
                                    w.setThunderDuration(seconds * 20);
                                }
                                break;
                        }
                        return Json.obj("world", w.getName(), "weather", weather.name().toLowerCase(Locale.ROOT));
                    }));
                })
                .build();
    }

    private vn.uiacat.umcp.core.mcp.Tool setBlock() {
        return Tools.define("set_block")
                .title("Place a block")
                .description("Sets one block. 'block' is a block name such as oak_planks, or full block data such as "
                        + "minecraft:oak_stairs[facing=north,half=bottom]; use air to remove a block. The chunk must "
                        + "be loaded. This does not respect region-protection plugins. Command blocks cannot be placed.")
                .group("world")
                .write(true, true)
                .schema(Tools.schema()
                        .string("world", "World name. Defaults to the main world.", false, 1, 64)
                        .integer("x", "Block X.", true, (long) -COORD_LIMIT, (long) COORD_LIMIT)
                        .integer("y", "Block Y.", true, -2048L, 2048L)
                        .integer("z", "Block Z.", true, (long) -COORD_LIMIT, (long) COORD_LIMIT)
                        .string("block", "Block name or block data string.", true, 1, 256)
                        .build())
                .precheck((ctx, args) -> {
                    String blockId = Args.blockId(Args.string(args, "block", 256));
                    BlockPolicy policy = blockPolicy(settings.get());
                    ctx.onGameThread(() -> parseBlock(blockId, policy));
                })
                .handler((ctx, args) -> {
                    String worldName = Args.optString(args, "world", 64);
                    int x = Args.blockCoord(args, "x");
                    int y = Args.blockCoord(args, "y");
                    int z = Args.blockCoord(args, "z");
                    String blockId = Args.blockId(Args.string(args, "block", 256));
                    BlockPolicy policy = blockPolicy(settings.get());
                    return ToolResult.data(ctx.onGameThread(() -> {
                        World w = world(worldName);
                        requireLoaded(w, x, y, z);
                        BlockData data = parseBlock(blockId, policy);
                        Block b = w.getBlockAt(x, y, z);
                        String before = b.getBlockData().getAsString();
                        b.setBlockData(data, true);
                        return Json.obj("world", w.getName(), "x", (long) x, "y", (long) y, "z", (long) z,
                                "previous", before, "block", data.getAsString());
                    }));
                })
                .build();
    }

    private vn.uiacat.umcp.core.mcp.Tool fillBlocks() {
        return Tools.define("fill_blocks")
                .title("Fill a region with a block")
                .description("Fills the box between two corners (inclusive) with one block. Large regions are "
                        + "placed over several ticks so the server keeps running; the maximum size is set by the "
                        + "server's configuration. All chunks of the region must be loaded. With only_air=true, "
                        + "existing blocks are left alone. There is no undo. Does not respect region-protection "
                        + "plugins. Command blocks cannot be placed.")
                .group("world")
                .write(true, true)
                .schema(Tools.schema()
                        .string("world", "World name. Defaults to the main world.", false, 1, 64)
                        .integer("x1", "First corner X.", true, (long) -COORD_LIMIT, (long) COORD_LIMIT)
                        .integer("y1", "First corner Y.", true, -2048L, 2048L)
                        .integer("z1", "First corner Z.", true, (long) -COORD_LIMIT, (long) COORD_LIMIT)
                        .integer("x2", "Opposite corner X.", true, (long) -COORD_LIMIT, (long) COORD_LIMIT)
                        .integer("y2", "Opposite corner Y.", true, -2048L, 2048L)
                        .integer("z2", "Opposite corner Z.", true, (long) -COORD_LIMIT, (long) COORD_LIMIT)
                        .string("block", "Block name or block data string.", true, 1, 256)
                        .bool("only_air", "Only replace air (default false).", false)
                        .build())
                .precheck((ctx, args) -> {
                    PaperSettings s = settings.get();
                    fillVolume(region(args), s);
                    String blockId = Args.blockId(Args.string(args, "block", 256));
                    BlockPolicy policy = blockPolicy(s);
                    ctx.onGameThread(() -> parseBlock(blockId, policy));
                })
                .handler((ctx, args) -> fill(ctx, args))
                .build();
    }

    private static Region region(Map<String, Object> args) throws ToolException {
        return Region.of(Args.blockCoord(args, "x1"), Args.blockCoord(args, "y1"),
                Args.blockCoord(args, "z1"), Args.blockCoord(args, "x2"), Args.blockCoord(args, "y2"),
                Args.blockCoord(args, "z2"));
    }

    /** The number of blocks, unless that is more than one call may ever fill. */
    private static long fillVolume(Region region, PaperSettings s) throws ToolException {
        long volume = region.volume();
        if (volume > s.fillMaxBlocks) {
            throw new ToolException("The region has " + (volume == Long.MAX_VALUE ? "too many" : String.valueOf(volume))
                    + " blocks; the limit is " + s.fillMaxBlocks + " (tools.limits.fill-max-blocks). Fill in smaller parts.");
        }
        return volume;
    }

    private ToolResult fill(ToolContext ctx, Map<String, Object> args) throws Exception {
        String worldName = Args.optString(args, "world", 64);
        Region region = region(args);
        String blockId = Args.blockId(Args.string(args, "block", 256));
        boolean onlyAir = Args.flag(args, "only_air", false);
        PaperSettings s = settings.get();
        BlockPolicy policy = blockPolicy(s);
        long volume = fillVolume(region, s);
        // First main-thread step: everything that can be refused is checked before a single block changes.
        record Prepared(java.util.UUID worldId, String worldName, BlockData data) {
        }
        Prepared prepared = ctx.onGameThread(() -> {
            World w = world(worldName);
            if (region.minY < w.getMinHeight() || region.maxY >= w.getMaxHeight()) {
                throw new ToolException("The region leaves the height range of world '" + w.getName() + "' ("
                        + w.getMinHeight() + " to " + (w.getMaxHeight() - 1) + ").");
            }
            for (int[] c : region.chunks((int) Math.min(volume, 4096))) {
                if (!w.isChunkLoaded(c[0], c[1])) {
                    throw new ToolException("Part of the region is in an unloaded chunk (chunk " + c[0] + ", " + c[1]
                            + "). Tools never load chunks; ask a player to go there or fill a smaller region.");
                }
            }
            return new Prepared(w.getUID(), w.getName(), parseBlock(blockId, policy));
        });

        Region.Cursor cursor = region.cursor();
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(FILL_DEADLINE_MS);
        long[] totals = new long[3]; // changed, unchanged, skipped because only_air
        String stopped = null;
        boolean finished = false;
        while (!finished && stopped == null) {
            if (System.nanoTime() > deadline) {
                stopped = "the " + (FILL_DEADLINE_MS / 1000) + " second limit was reached";
                break;
            }
            long[] batch;
            try {
                batch = ctx.onGameThread(() -> placeBatch(prepared.worldId(), cursor, s.fillBatchBlocks,
                        prepared.data(), onlyAir));
            } catch (ToolException e) {
                throw new ToolException(e.getMessage() + " (" + totals[0] + " blocks had already been placed.)");
            }
            totals[0] += batch[0];
            totals[1] += batch[1];
            totals[2] += batch[2];
            finished = batch[3] == 1;
            if (batch[4] == 1) {
                stopped = "a chunk of the region was unloaded while filling";
            }
        }
        Map<String, Object> result = Json.obj("world", prepared.worldName(), "volume", volume,
                "placed", totals[0], "already_that_block", totals[1], "skipped_not_air", totals[2],
                "block", prepared.data().getAsString(), "complete", stopped == null);
        if (stopped != null) {
            result.put("stopped_because", stopped);
        }
        return ToolResult.data(result);
    }

    /**
     * Places up to {@code max} blocks from the cursor. Returns {changed, unchanged, skipped, finished(0/1),
     * chunkGone(0/1)}. Runs on the main thread, one batch per tick.
     */
    private long[] placeBatch(java.util.UUID worldId, Region.Cursor cursor, int max, BlockData data, boolean onlyAir)
            throws ToolException {
        World w = server.getWorld(worldId);
        if (w == null) {
            throw new ToolException("The world was unloaded while filling.");
        }
        long changed = 0;
        long same = 0;
        long skipped = 0;
        int done = 0;
        boolean finished = false;
        boolean chunkGone = false;
        int lastCx = Integer.MIN_VALUE;
        int lastCz = Integer.MIN_VALUE;
        while (done < max) {
            if (!cursor.advance()) {
                finished = true;
                break;
            }
            int cx = cursor.x() >> 4;
            int cz = cursor.z() >> 4;
            if (cx != lastCx || cz != lastCz) {
                if (!w.isChunkLoaded(cx, cz)) {
                    chunkGone = true;
                    break;
                }
                lastCx = cx;
                lastCz = cz;
            }
            Block b = w.getBlockAt(cursor.x(), cursor.y(), cursor.z());
            if (onlyAir && !b.getType().isAir()) {
                skipped++;
            } else if (b.getBlockData().equals(data)) {
                same++;
            } else {
                b.setBlockData(data, true);
                changed++;
            }
            done++;
        }
        return new long[] {changed, same, skipped, finished ? 1 : 0, chunkGone ? 1 : 0};
    }

    // ================================================================================================== console

    private vn.uiacat.umcp.core.mcp.Tool runCommand() {
        return Tools.define("run_command")
                .title("Run a server command")
                .description("Runs a console command. Only commands that an admin listed in "
                        + "tools.run-command.allowed can run; the list is empty by default, so this tool refuses "
                        + "everything until it is set up. Commands such as op, stop, execute and umcp can never run.")
                .group("console")
                .write(true, false)
                .schema(Tools.schema()
                        .string("command", "The command without the leading slash.", true, 1, CommandPolicy.MAX_LENGTH)
                        .build())
                .precheck((ctx, args) -> allowedCommand(settings.get(), args))
                .handler((ctx, args) -> {
                    PaperSettings s = settings.get();
                    String command = allowedCommand(s, args);
                    ctx.log().info("AI run_command: " + command);
                    List<String> output = new ArrayList<>();
                    // say, me, msg ... show the sender's name: only the console's name is fit for players to see
                    boolean capture = s.captureCommandOutput && !CommandPolicy.namesTheSender(command);
                    boolean success = ctx.onGameThread(() -> AiExecution.run(() -> {
                        CommandSender sender = capture
                                ? server.createCommandSender(c -> {
                                    synchronized (output) {
                                        if (output.size() < 20) {
                                            output.add(Text.sanitize(PlainTextComponentSerializer.plainText()
                                                    .serialize(c), 200));
                                        }
                                    }
                                })
                                : server.getConsoleSender();
                        return server.dispatchCommand(sender, command);
                    }));
                    Map<String, Object> result = Json.obj("command", command, "success", success);
                    synchronized (output) {
                        if (!output.isEmpty()) {
                            result.put("output", new ArrayList<Object>(output));
                        }
                    }
                    if (!capture) {
                        result.put("note", (s.captureCommandOutput
                                ? "This command shows the sender's name, so it ran as the server console (Server); "
                                : "") + "Output is not captured; 'success' only says whether the server accepted "
                                + "the command.");
                    }
                    return ToolResult.data(result);
                })
                .build();
    }

    // ================================================================================================== helpers

    /** The command to dispatch; throws with the reason if it can never run. */
    private String allowedCommand(PaperSettings s, Map<String, Object> args) throws ToolException {
        CommandPolicy.Decision decision = commandPolicy(s).check(Args.string(args, "command",
                CommandPolicy.MAX_LENGTH));
        if (!decision.allowed()) {
            throw new ToolException("Command refused: " + decision.reason() + ".");
        }
        return decision.command();
    }

    /** The message as players will see it; throws if nothing is left to show. */
    private static String message(Map<String, Object> args) throws ToolException {
        String text = Args.cleanText(Args.string(args, "message", 1000), MAX_MESSAGE_CHARS);
        if (text.isEmpty()) {
            throw new ToolException("The message is empty after removing formatting.");
        }
        return text;
    }

    /** Main thread only. The item that name stands for, unless it may never be handed out. */
    private static Material givableItem(String item, BlockPolicy policy) throws ToolException {
        Material material = Material.matchMaterial(item);
        if (material == null || !material.isItem() || material.isAir()) {
            throw new ToolException("'" + Text.sanitize(item, 60) + "' is not an item that can be given.");
        }
        if (policy.itemDenied(material.getKey().toString())) {
            throw new ToolException("'" + material.getKey() + "' can never be given through this tool.");
        }
        return material;
    }

    private BlockPolicy blockPolicy(PaperSettings s) {
        refresh(s);
        return blockPolicy;
    }

    private CommandPolicy commandPolicy(PaperSettings s) {
        refresh(s);
        return commandPolicy;
    }

    private synchronized void refresh(PaperSettings s) {
        if (policiesFor != s) {
            blockPolicy = new BlockPolicy(s.extraDeniedBlocks, s.extraDeniedItems);
            Set<String> extraDenied = new HashSet<>(s.extraDeniedBlocks);
            extraDenied.addAll(s.extraDeniedItems);
            commandPolicy = new CommandPolicy(s.commandAllowlist, extraDenied);
            policiesFor = s;
        }
    }

    /** Main thread only. */
    private World world(String name) throws ToolException {
        if (name == null) {
            List<World> all = server.getWorlds();
            if (all.isEmpty()) {
                throw new ToolException("The server has no loaded worlds.");
            }
            return all.get(0);
        }
        World w = server.getWorld(name);
        if (w == null) {
            throw new ToolException("There is no world named '" + Text.sanitize(name, 40)
                    + "'. Use list_worlds to see the loaded worlds.");
        }
        return w;
    }

    /** Main thread only. */
    private Player player(String name) throws ToolException {
        Player p = server.getPlayerExact(name);
        if (p == null) {
            throw new ToolException("Player '" + Text.sanitize(name, 40) + "' is not online.");
        }
        return p;
    }

    /** Main thread only: the height range, and that the chunk is loaded (tools never load chunks). */
    private static void requireLoaded(World w, int x, int y, int z) throws ToolException {
        if (y < w.getMinHeight() || y >= w.getMaxHeight()) {
            throw new ToolException("y=" + y + " is outside the height range of world '" + w.getName() + "' ("
                    + w.getMinHeight() + " to " + (w.getMaxHeight() - 1) + ").");
        }
        if (!w.isChunkLoaded(x >> 4, z >> 4)) {
            throw new ToolException(notLoaded(x, z));
        }
    }

    private static String notLoaded(int x, int z) {
        return "The chunk at x=" + x + ", z=" + z + " is not loaded (no player is near it). Tools never load "
                + "chunks, to protect the server from lag.";
    }

    /** Main thread only. Accepts a material name or block data; refuses blocks the policy forbids. */
    private BlockData parseBlock(String blockId, BlockPolicy policy) throws ToolException {
        BlockData data;
        try {
            data = server.createBlockData(blockId.toLowerCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new ToolException("'" + Text.sanitize(blockId, 80) + "' is not a valid block name or block data.");
        }
        String key = data.getMaterial().getKey().toString();
        if (policy.blockDenied(key)) {
            throw new ToolException("'" + key + "' can never be placed through this tool.");
        }
        return data;
    }

    private static void putLocation(Map<String, Object> row, Location l) {
        World w = l.getWorld();
        row.put("world", w == null ? null : w.getName());
        row.put("x", (long) l.getBlockX());
        row.put("y", (long) l.getBlockY());
        row.put("z", (long) l.getBlockZ());
    }

    private static Component aiLine(String text) {
        return Component.text("[AI] ", NamedTextColor.AQUA).append(Component.text(text, NamedTextColor.WHITE));
    }

    private static double round(double v) {
        return Double.isFinite(v) ? Math.round(v * 100.0) / 100.0 : 0.0;
    }
}
