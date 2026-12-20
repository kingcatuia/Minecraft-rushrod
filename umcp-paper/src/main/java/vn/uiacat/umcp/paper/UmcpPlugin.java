package vn.uiacat.umcp.paper;

import io.papermc.paper.event.player.AsyncChatEvent;
import java.io.IOException;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;
import java.util.logging.Level;
import org.bukkit.command.PluginCommand;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;
import vn.uiacat.umcp.core.UmcpCore;
import vn.uiacat.umcp.core.chat.ChatService;
import vn.uiacat.umcp.core.chat.provider.AiProviders;
import vn.uiacat.umcp.core.chat.provider.HttpJsonClient;
import vn.uiacat.umcp.core.config.ConfigSource;
import vn.uiacat.umcp.core.config.UmcpSettings;
import vn.uiacat.umcp.paper.chat.ChatAccess;
import vn.uiacat.umcp.paper.chat.ChatHost;
import vn.uiacat.umcp.paper.chat.ChatListener;
import vn.uiacat.umcp.paper.tools.PaperTools;

/**
 * Universal Minecraft MCP Connector for Paper, by King Cat Uia.
 *
 * <p>The plugin is a thin adapter: the MCP gateway, authentication, credentials and the AI chat engine live in
 * {@code umcp-core} and know nothing about Minecraft. This class wires them to the server: it reads the config, gives
 * the core a bridge to the main thread, registers the Minecraft tools, the {@code /umcp} command and the chat listener,
 * and shuts everything down in an order that never leaves a caller waiting on a stopped server.
 */
public final class UmcpPlugin extends JavaPlugin implements Listener, ChatHost {
    /** What {@link #reloadAndRestart} found. */
    record RestartOutcome(boolean ok, String badConfig, List<String> errors, List<String> warnings, String listening) {
    }

    private final AtomicReference<PaperSettings> paper = new AtomicReference<>(PaperSettings.parse(
            ConfigSource.ofMap(java.util.Map.of()), new ArrayList<>()));
    private final Set<UUID> online = ConcurrentHashMap.newKeySet();
    private volatile String language = "vi";
    private volatile UmcpCore core;
    private volatile ChatService chat;
    private volatile PaperGameThread gameThread;
    private volatile PaperLogger logger;
    private volatile ConfigStore store;

    // main thread only
    private ChatListener chatListener;
    private EventPriority chatListenerPriority;

    // ============================================================================================ lifecycle

    @Override
    public void onEnable() {
        try {
            enable();
        } catch (LinkageError e) {
            // A method or class this plugin was built against is missing: a server version it does not support.
            getLogger().log(Level.SEVERE, Msg.LOG_INCOMPATIBLE.text("en", String.valueOf(e.getMessage())), e);
            getLogger().severe(Msg.LOG_INCOMPATIBLE.text("vi", String.valueOf(e.getMessage())));
            getServer().getPluginManager().disablePlugin(this);
        } catch (RuntimeException e) {
            getLogger().log(Level.SEVERE, Msg.LOG_ENABLE_FAILED.text("en", e.getClass().getSimpleName()), e);
            getLogger().severe(Msg.LOG_ENABLE_FAILED.text("vi", e.getClass().getSimpleName()));
            getServer().getPluginManager().disablePlugin(this);
        }
    }

    private void enable() {
        saveDefaultConfig();
        store = new ConfigStore(getDataFolder());
        YamlConfiguration yaml;
        try {
            yaml = store.load();
        } catch (IOException | InvalidConfigurationException e) {
            // The language is not known yet, so say it in both. Only the position is logged, never the file's text.
            getLogger().severe(Msg.LOG_CONFIG_UNREADABLE.text("vi", Fmt.yamlProblem(e, "vi")));
            getLogger().severe(Msg.LOG_CONFIG_UNREADABLE.text("en", Fmt.yamlProblem(e, "en")));
            getServer().getPluginManager().disablePlugin(this);
            return;
        }
        ConfigSource file = new BukkitConfigSource(yaml);
        ConfigCheck.Tracker source = new ConfigCheck.Tracker(file); // remembers which keys were read, to spot typos
        UmcpSettings settings = UmcpSettings.parse(source);
        List<String> paperProblems = new ArrayList<>();
        PaperSettings paperSettings = PaperSettings.parse(source, paperProblems);
        paper.set(paperSettings);
        language = settings.language;
        PaperLogger log = new PaperLogger(getLogger());
        log.debug(paperSettings.debug);
        logger = log;
        log.debug("Server " + getServer().getBukkitVersion() + ", plugin " + getPluginMeta().getVersion());

        PaperGameThread bridge = new PaperGameThread(new PaperGameThread.MainThread() {
            @Override
            public boolean isMainThread() {
                return getServer().isPrimaryThread();
            }

            @Override
            public void execute(Runnable task) {
                getServer().getScheduler().runTask(UmcpPlugin.this, task);
            }
        });
        gameThread = bridge;

        UmcpCore c = new UmcpCore(getDataFolder().toPath(), log, bridge, new PaperAdminNotifier(this),
                getPluginMeta().getVersion(), Clock.systemUTC());
        new PaperTools(this, paper::get).registerAll(c.tools());

        ChatService cs = new ChatService(settings.chat, c.engine(), c.audit(), c.log(), c.clock(), () -> {
            String endpointId = c.credentials().current().endpointId();
            return endpointId == null ? List.of() : List.of(endpointId); // never repeat the secret endpoint in a chat
        }, providerSettings -> AiProviders.create(providerSettings, new HttpJsonClient()));
        c.addMaintenanceTask(cs::sweep);
        core = c;
        chat = cs;

        for (Player p : getServer().getOnlinePlayers()) {
            online.add(p.getUniqueId());
        }
        getServer().getPluginManager().registerEvents(this, this);
        registerChatListener();
        registerCommand();

        UmcpCore.StartReport report = c.start(settings);
        for (String problem : paperProblems) {
            log.warn(Msg.LOG_CONFIG_PROBLEM.text(language, problem));
        }
        for (String finding : ConfigCheck.findings(file, source, settings, ChatAccess.knownGroups(c.tools()))) {
            log.warn(Msg.LOG_CONFIG_PROBLEM.text(language, finding));
        }
        for (String warning : report.warnings()) {
            log.warn(Msg.LOG_CONFIG_PROBLEM.text(language, warning));
        }
        if (report.ok()) {
            log.info(Msg.LOG_STARTED.text(language, report.listening()));
            if (report.firstRun()) {
                log.info(Msg.LOG_FIRST_RUN.text(language));
            }
        } else {
            for (String error : report.errors()) {
                log.error(Msg.LOG_START_FAILED.text(language, error), null);
            }
        }
        ChatService.Status chatStatus = cs.status();
        log.info(Msg.LOG_CHAT_STATE.text(language,
                (chatStatus.enabled() ? Msg.WORD_ON : Msg.WORD_OFF).text(language),
                chatStatus.providerId().isEmpty() ? "-" : chatStatus.providerId()));
    }

    private void registerCommand() {
        PluginCommand command = getCommand("umcp");
        if (command == null) {
            logWarn(Msg.LOG_NO_COMMAND.text(language));
            return;
        }
        UmcpCommand handler = new UmcpCommand(this);
        command.setExecutor(handler);
        command.setTabCompleter(handler);
    }

    @Override
    public void onDisable() {
        ChatListener listener = chatListener;
        if (listener != null) {
            HandlerList.unregisterAll(listener);
            chatListener = null;
        }
        PaperGameThread bridge = gameThread;
        if (bridge != null) {
            bridge.shutdown(); // first: tool calls waiting for the main thread fail now instead of after their timeout
        }
        ChatService cs = chat;
        if (cs != null) {
            cs.close();
        }
        UmcpCore c = core;
        if (c != null) {
            c.stop();
            logInfo(Msg.LOG_STOPPED.text(language));
        }
        getServer().getScheduler().cancelTasks(this);
        online.clear();
    }

    // ============================================================================================ configuration

    /**
     * Re-reads config.yml and restarts the service with it. A config that does not parse, or that has a fatal
     * problem, is refused and the running service is left alone. Blocking: call it from a worker thread.
     */
    RestartOutcome reloadAndRestart() {
        String lang = language;
        YamlConfiguration yaml;
        try {
            yaml = store.load();
        } catch (IOException | InvalidConfigurationException e) {
            return new RestartOutcome(false, Fmt.yamlProblem(e, lang), List.of(), List.of(), "");
        }
        ConfigSource file = new BukkitConfigSource(yaml);
        ConfigCheck.Tracker source = new ConfigCheck.Tracker(file);
        UmcpSettings next = UmcpSettings.parse(source);
        if (!next.fatalProblems().isEmpty()) {
            return new RestartOutcome(false, String.join("; ", next.fatalProblems()), List.of(), List.of(), "");
        }
        List<String> paperProblems = new ArrayList<>();
        PaperSettings nextPaper = PaperSettings.parse(source, paperProblems);
        paper.set(nextPaper);
        language = next.language;
        logger.debug(nextPaper.debug);
        UmcpCore.StartReport report = core.restart(next);
        chat.configure(next.chat);
        sync(this::registerChatListener);
        List<String> warnings = new ArrayList<>(report.warnings());
        warnings.addAll(paperProblems);
        warnings.addAll(ConfigCheck.findings(file, source, next, ChatAccess.knownGroups(core.tools())));
        return new RestartOutcome(report.ok(), null, report.errors(), warnings, report.listening());
    }

    /**
     * (Re)registers the chat listener at the configured priority. The priority can only be given when a listener is
     * registered, so a changed value replaces the listener. Main thread only.
     */
    private void registerChatListener() {
        EventPriority priority;
        try {
            priority = EventPriority.valueOf(paper.get().chatListenerPriority);
        } catch (IllegalArgumentException e) {
            priority = EventPriority.LOWEST;
        }
        if (chatListener != null && chatListenerPriority == priority) {
            return;
        }
        if (chatListener != null) {
            HandlerList.unregisterAll(chatListener);
        }
        ChatListener listener = new ChatListener(this);
        getServer().getPluginManager().registerEvent(AsyncChatEvent.class, listener, priority, (ignored, event) -> {
            if (event instanceof AsyncChatEvent chatEvent) {
                try {
                    listener.handle(chatEvent);
                } catch (RuntimeException e) { // a bug here must never break everybody's chat
                    logger.error("AI chat listener failed", e);
                }
            }
        }, this, true);
        chatListener = listener;
        chatListenerPriority = priority;
    }

    // ============================================================================================ players

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent event) {
        online.add(event.getPlayer().getUniqueId());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        UUID id = event.getPlayer().getUniqueId();
        online.remove(id);
        ChatService cs = chat;
        if (cs != null) {
            cs.playerLeft(id.toString());
        }
    }

    // ============================================================================================ shared with the command and the chat

    @Override
    public Plugin plugin() {
        return this;
    }

    @Override
    public UmcpCore core() {
        return core;
    }

    @Override
    public ChatService chat() {
        return chat;
    }

    @Override
    public String language() {
        return language;
    }

    @Override
    public boolean isOnline(UUID id) {
        return online.contains(id);
    }

    @Override
    public void sync(Runnable task) {
        if (getServer().isPrimaryThread()) {
            task.run();
            return;
        }
        try {
            getServer().getScheduler().runTask(this, task);
        } catch (RuntimeException e) {
            // the plugin is being disabled: nobody is left to show it to
        }
    }

    /** Runs blocking work (disk, network, waiting for the main thread) away from the game loop. */
    void async(Runnable task) {
        try {
            getServer().getScheduler().runTaskAsynchronously(this, task);
        } catch (RuntimeException e) {
            // the plugin is being disabled
        }
    }

    @Override
    public void warn(String message) {
        logWarn(message);
    }

    void logInfo(String message) {
        PaperLogger log = logger;
        if (log != null) {
            log.info(message);
        } else {
            getLogger().info(PaperLogger.clean(message));
        }
    }

    void logWarn(String message) {
        PaperLogger log = logger;
        if (log != null) {
            log.warn(message);
        } else {
            getLogger().warning(PaperLogger.clean(message));
        }
    }

    PaperLogger logger() {
        return logger;
    }

    PaperSettings paperSettings() {
        return paper.get();
    }

    ConfigStore store() {
        return store;
    }
}
