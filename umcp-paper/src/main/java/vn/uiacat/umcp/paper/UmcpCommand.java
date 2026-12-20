package vn.uiacat.umcp.paper;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.entity.Player;
import vn.uiacat.umcp.core.SelfTest;
import vn.uiacat.umcp.core.UmcpCore;
import vn.uiacat.umcp.core.auth.CredentialException;
import vn.uiacat.umcp.core.auth.CredentialService;
import vn.uiacat.umcp.core.auth.IssuedCredentials;
import vn.uiacat.umcp.core.auth.RotateScope;
import vn.uiacat.umcp.core.chat.ChatService;
import vn.uiacat.umcp.core.chat.provider.AiProvider;
import vn.uiacat.umcp.core.mcp.AiExecution;
import vn.uiacat.umcp.core.mcp.PendingActionManager;
import vn.uiacat.umcp.core.mcp.SessionManager;
import vn.uiacat.umcp.core.mcp.Tool;
import vn.uiacat.umcp.core.mcp.ToolPolicy;
import vn.uiacat.umcp.core.mcp.ToolRegistry;
import vn.uiacat.umcp.paper.chat.ChatAccess;
import vn.uiacat.umcp.paper.tools.Args;

/**
 * The {@code /umcp} command. {@link Cmd} decides what was typed and who may run it; this class does it.
 *
 * <p>Rules every sub-command follows:
 * <ul>
 *   <li>Nothing here runs while the AI is executing a tool ({@link AiExecution}): the AI can never reach admin
 *       commands, approvals or credentials through {@code run_command}.</li>
 *   <li>Disk and network work (self-test, rotating credentials, restart, export, provider check) runs on a worker
 *       thread and the answer is sent back on the main thread; the game loop never waits for it.</li>
 *   <li>Secrets: the access token is shown once, in a private message, to the player who ran the command. The
 *       console, RCON and command blocks never get a secret, only masked values and a pointer to what to do.</li>
 * </ul>
 */
final class UmcpCommand implements TabExecutor {
    private final UmcpPlugin plugin;

    UmcpCommand(UmcpPlugin plugin) {
        this.plugin = plugin;
    }

    // ============================================================================================ entry points

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (AiExecution.active()) {
            sender.sendMessage(line(NamedTextColor.RED, Msg.REFUSED_FROM_AI));
            return true;
        }
        Cmd.Parsed parsed = Cmd.parse(args);
        if (!parsed.ok()) {
            sender.sendMessage(line(NamedTextColor.RED, parsed.error(), parsed.errorArg()));
            return true;
        }
        if (!Cmd.allowed(parsed, sender::hasPermission)) {
            sender.sendMessage(line(NamedTextColor.RED, Msg.NO_PERMISSION));
            return true;
        }
        try {
            run(sender, parsed);
        } catch (RuntimeException e) {
            plugin.logger().error("/umcp " + String.join(" ", args) + " failed", e);
            sender.sendMessage(line(NamedTextColor.RED, Msg.INTERNAL_ERROR));
        }
        return true;
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (AiExecution.active()) {
            return List.of();
        }
        return Cmd.complete(args, sender::hasPermission, new Cmd.Suggestions() {
            @Override
            public List<String> pendingIds() {
                UmcpCore core = plugin.core();
                List<String> ids = new ArrayList<>();
                if (core != null) {
                    for (PendingActionManager.Pending p : core.pending().list()) {
                        if (p.status() == PendingActionManager.Status.PENDING) {
                            ids.add(p.id());
                        }
                    }
                }
                return ids;
            }

            @Override
            public List<String> providerIds() {
                ChatService chat = plugin.chat();
                return chat == null ? List.of() : chat.settings().providerIds();
            }

            @Override
            public List<String> playerNames() {
                List<String> names = new ArrayList<>();
                for (Player p : plugin.getServer().getOnlinePlayers()) {
                    names.add(p.getName());
                }
                return names;
            }
        });
    }

    private void run(CommandSender sender, Cmd.Parsed p) {
        switch (p.sub()) {
            case HELP:
                help(sender);
                break;
            case STATUS:
                status(sender);
                break;
            case CREDENTIALS:
                credentials(sender);
                break;
            case REGENERATE:
                rotate(sender, p, true);
                break;
            case REVOKE:
                rotate(sender, p, false);
                break;
            case RESTART:
                restart(sender);
                break;
            case TOOLS:
                tools(sender);
                break;
            case TEST:
                selfTest(sender);
                break;
            case SESSIONS:
                sessions(sender);
                break;
            case EXPORT:
                export(sender);
                break;
            case PENDING:
                pending(sender);
                break;
            case CONFIRM:
                decide(sender, p.arg(), true);
                break;
            case DENY:
                decide(sender, p.arg(), false);
                break;
            case CHAT:
                chat(sender, p);
                break;
            default:
                sender.sendMessage(line(NamedTextColor.RED, Msg.INTERNAL_ERROR));
                break;
        }
    }

    // ============================================================================================ small helpers

    private Component line(NamedTextColor color, Msg message, Object... args) {
        return Say.line(color, message.text(plugin.language(), args));
    }

    private String word(Msg message) {
        return message.text(plugin.language());
    }

    private String yesNo(boolean value) {
        return word(value ? Msg.WORD_YES : Msg.WORD_NO);
    }

    private String onOff(boolean value) {
        return word(value ? Msg.WORD_ON : Msg.WORD_OFF);
    }

    private static void sendAll(CommandSender to, List<Component> lines) {
        for (Component line : lines) {
            to.sendMessage(line);
        }
    }

    /** From a worker thread: shows the lines on the main thread. */
    private void later(CommandSender to, List<Component> lines) {
        plugin.sync(() -> sendAll(to, lines));
    }

    private static String actor(CommandSender sender) {
        if (sender instanceof Player || !(sender instanceof ConsoleCommandSender)) {
            return Args.cleanText(sender.getName(), 40);
        }
        return "console";
    }

    private void audit(CommandSender by, String command, Map<String, Object> extra) {
        UmcpCore core = plugin.core();
        if (core == null) {
            return;
        }
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("actor", actor(by));
        fields.put("command", command);
        fields.putAll(extra);
        core.audit().record("admin.command", fields);
    }

    private boolean running(CommandSender sender) {
        UmcpCore core = plugin.core();
        if (core != null && core.state() == UmcpCore.State.RUNNING) {
            return true;
        }
        sender.sendMessage(line(NamedTextColor.RED, Msg.SERVICE_NOT_RUNNING));
        return false;
    }

    private String scopeName(RotateScope scope) {
        switch (scope) {
            case TOKEN:
                return word(Msg.SCOPE_TOKEN);
            case ENDPOINT:
                return word(Msg.SCOPE_ENDPOINT);
            default:
                return word(Msg.SCOPE_ALL);
        }
    }

    // ============================================================================================ help / status / tools

    private void help(CommandSender sender) {
        List<Component> out = new ArrayList<>();
        out.add(line(NamedTextColor.GOLD, Msg.HELP_TITLE));
        List<Msg> visible = Cmd.help(sender::hasPermission);
        if (visible.isEmpty()) {
            out.add(line(NamedTextColor.GRAY, Msg.HELP_NONE));
        }
        String prefix = plugin.chat() == null ? "@ai" : plugin.chat().settings().prefix;
        for (Msg m : visible) {
            out.add(line(NamedTextColor.WHITE, m, prefix));
        }
        sendAll(sender, out);
    }

    private void status(CommandSender sender) {
        UmcpCore core = plugin.core();
        UmcpCore.StatusSnapshot st = core.status();
        boolean up = st.state() == UmcpCore.State.RUNNING;
        List<Component> out = new ArrayList<>();
        out.add(line(up ? NamedTextColor.GREEN : NamedTextColor.RED, Msg.STATUS_TITLE, st.state().name()));
        if (up) {
            out.add(line(NamedTextColor.WHITE, Msg.STATUS_LISTEN, st.listening(), yesNo(st.tls())));
            out.add(line(NamedTextColor.WHITE, Msg.STATUS_URL, st.maskedUrl()));
        }
        out.add(line(NamedTextColor.WHITE, Msg.STATUS_AUTH, st.authMode(), st.endpointMode(), st.generation()));
        out.add(st.tokenActive()
                ? line(NamedTextColor.WHITE, Msg.STATUS_TOKEN_ACTIVE, orDash(st.tokenHint()), Fmt.time(st.tokenCreated()))
                : line(NamedTextColor.YELLOW, Msg.STATUS_TOKEN_NONE));
        out.add(st.endpointActive()
                ? line(NamedTextColor.WHITE, Msg.STATUS_ENDPOINT_ACTIVE, Fmt.time(st.endpointCreated()))
                : line(NamedTextColor.YELLOW, Msg.STATUS_ENDPOINT_NONE));
        out.add(line(NamedTextColor.WHITE, Msg.STATUS_COUNTS, st.sessions(), st.streams(), st.pendingApprovals(),
                st.toolsRegistered(), st.toolsVisible()));
        out.add(line(NamedTextColor.WHITE, Msg.STATUS_TRAFFIC, st.requests(), st.authFailures(), st.lockouts(),
                st.rateLimited(), st.toolCalls(), st.toolErrors(), st.sessionsCut()));
        ChatService chat = plugin.chat();
        if (chat != null) {
            out.addAll(chatStatusLines(chat.status()));
        }
        sendAll(sender, out);
    }

    private static String orDash(String value) {
        return value == null || value.isBlank() ? "-" : value;
    }

    private List<Component> chatStatusLines(ChatService.Status st) {
        String key;
        if (st.keyPresent()) {
            key = word(Msg.WORD_KEY_SET) + " (" + st.keySource() + ")";
        } else if ("none".equals(st.keySource())) {
            key = word(Msg.WORD_NONE);
        } else {
            key = word(Msg.WORD_KEY_MISSING) + " (" + st.keySource() + ")";
        }
        String type = st.providerType().isEmpty() ? "-"
                : st.model().isEmpty() ? st.providerType() : st.providerType() + ", " + st.model();
        List<Component> out = new ArrayList<>();
        out.add(line(st.enabled() ? NamedTextColor.GREEN : NamedTextColor.GRAY, Msg.STATUS_CHAT, onOff(st.enabled()),
                orDash(st.providerId()), type, key, st.running(), st.conversations()));
        if (st.problem() != null) {
            out.add(line(NamedTextColor.YELLOW, Msg.STATUS_CHAT_PROBLEM, Args.cleanText(st.problem(), 200)));
        }
        return out;
    }

    private void tools(CommandSender sender) {
        UmcpCore core = plugin.core();
        ToolRegistry registry = core.tools();
        ToolPolicy policy = registry.policy();
        Map<String, List<String>> byGroup = new LinkedHashMap<>();
        for (String group : ChatAccess.knownGroups(registry)) {
            byGroup.put(group, new ArrayList<>());
        }
        List<Tool> all = registry.all();
        for (Tool tool : all) {
            byGroup.computeIfAbsent(tool.group(), g -> new ArrayList<>()).add(tool.name());
        }
        List<Component> out = new ArrayList<>();
        out.add(line(NamedTextColor.GOLD, Msg.TOOLS_HEADER, all.size()));
        for (Map.Entry<String, List<String>> entry : byGroup.entrySet()) {
            String group = entry.getKey();
            boolean on = policy.enabled(group);
            out.add(line(on ? NamedTextColor.GREEN : NamedTextColor.GRAY, Msg.TOOLS_GROUP, group, onOff(on),
                    yesNo(policy.requiresConfirmation(group))));
            if (!entry.getValue().isEmpty()) {
                out.add(Component.text(Msg.TOOLS_NAMES.text(plugin.language(), String.join(", ", entry.getValue())),
                        NamedTextColor.GRAY));
            }
        }
        out.add(line(NamedTextColor.GRAY, Msg.TOOLS_CHAT_NOTE));
        sendAll(sender, out);
    }

    // ============================================================================================ credentials

    private void credentials(CommandSender sender) {
        if (!running(sender)) {
            return;
        }
        UmcpCore core = plugin.core();
        // Only a player can be shown a secret, so only a player may take the one-time reveal away.
        Optional<CredentialService.Reveal> reveal = sender instanceof Player ? core.takeReveal() : Optional.empty();
        String token = reveal.map(CredentialService.Reveal::token).orElse(null);
        audit(sender, "credentials", Map.of("revealed", reveal.isPresent()));
        sendAll(sender, connectionLines(sender, token, reveal.isPresent()));
    }

    /**
     * What an admin sees about the connection. A player gets the endpoint address (in full right after it was created,
     * otherwise shortened with a copy button) and, when there is one, the new token. Everyone else gets masked values.
     */
    private List<Component> connectionLines(CommandSender to, String token, boolean fresh) {
        UmcpCore core = plugin.core();
        UmcpCore.StatusSnapshot st = core.status();
        String lang = plugin.language();
        boolean isPlayer = to instanceof Player;
        List<Component> out = new ArrayList<>();
        if (!st.endpointActive()) {
            out.add(line(NamedTextColor.YELLOW, Msg.CRED_ENDPOINT_NONE));
        } else if (!isPlayer) {
            out.add(line(NamedTextColor.WHITE, Msg.CRED_ENDPOINT_MASKED, core.maskedEndpointUrl()));
        } else {
            String url = core.endpointUrl();
            String shown = fresh ? url : Mask.url(url, core.credentials().current().endpointId());
            out.add(Say.copyable(NamedTextColor.WHITE, Msg.CRED_ENDPOINT.text(lang, shown), url,
                    word(Msg.CRED_COPY_HINT)));
        }
        if (!st.tokenActive()) {
            out.add(line(NamedTextColor.YELLOW, Msg.CRED_TOKEN_NONE));
        } else if (isPlayer && token != null) {
            out.add(Say.copyable(NamedTextColor.GREEN, Msg.CRED_TOKEN_NEW.text(lang, token), token,
                    word(Msg.CRED_COPY_HINT)));
        } else {
            out.add(line(NamedTextColor.WHITE, Msg.CRED_TOKEN_HIDDEN, orDash(st.tokenHint())));
        }
        if (!isPlayer) {
            out.add(line(NamedTextColor.GRAY, Msg.CRED_CONSOLE_HINT));
            return out;
        }
        out.add(line(NamedTextColor.GRAY, Msg.CRED_COPY_HINT));
        switch (st.authMode()) {
            case "endpoint-secret":
                out.add(line(NamedTextColor.GRAY, Msg.CRED_HOW_ENDPOINT_SECRET));
                break;
            case "both":
                out.add(line(NamedTextColor.GRAY, Msg.CRED_HOW_BOTH));
                break;
            default:
                out.add(line(NamedTextColor.GRAY, Msg.CRED_HOW_BEARER));
                break;
        }
        return out;
    }

    private void rotate(CommandSender sender, Cmd.Parsed p, boolean regenerate) {
        if (!running(sender)) {
            return;
        }
        RotateScope scope = p.scope();
        if (plugin.paperSettings().confirmDestructiveCommands && !p.confirm()) {
            String again = "/umcp " + (regenerate ? "regenerate " : "revoke ") + scope.name().toLowerCase(Locale.ROOT)
                    + " confirm";
            sender.sendMessage(line(NamedTextColor.YELLOW, Msg.ROTATE_CONFIRM, scopeName(scope), again));
            return;
        }
        UmcpCore core = plugin.core();
        String who = actor(sender);
        boolean isPlayer = sender instanceof Player;
        plugin.async(() -> {
            List<Component> out = new ArrayList<>();
            long cutBefore = core.status().sessionsCut();
            try {
                if (regenerate) {
                    // A player is shown the new token straight from the result. Anyone else cannot be shown a secret,
                    // so for them it is kept for a short while for /umcp credentials or /umcp export.
                    IssuedCredentials issued = core.regenerate(scope, who, !isPlayer);
                    long cut = Math.max(0, core.status().sessionsCut() - cutBefore);
                    RotateScope changed = issued.tokenChanged() && issued.endpointChanged() ? RotateScope.ALL
                            : issued.endpointChanged() ? RotateScope.ENDPOINT : RotateScope.TOKEN;
                    out.add(line(NamedTextColor.GREEN, Msg.REGENERATE_DONE, scopeName(changed), cut));
                    out.addAll(connectionLines(sender, issued.token(), true));
                } else {
                    core.revoke(scope, who);
                    long cut = Math.max(0, core.status().sessionsCut() - cutBefore);
                    out.add(line(NamedTextColor.GREEN, Msg.REVOKE_DONE, scopeName(scope), cut));
                }
            } catch (CredentialException e) {
                switch (e.code()) {
                    case ENDPOINT_IS_FIXED:
                        out.add(line(NamedTextColor.RED, Msg.ROTATE_ENDPOINT_FIXED));
                        break;
                    case NOTHING_TO_REVOKE:
                        out.add(line(NamedTextColor.YELLOW, Msg.ROTATE_NOTHING));
                        break;
                    default:
                        plugin.logger().error("Credentials could not be saved", e);
                        out.add(line(NamedTextColor.RED, Msg.ROTATE_PERSIST_FAILED));
                        break;
                }
            } catch (RuntimeException e) {
                plugin.logger().error("Credential change failed", e);
                out.add(line(NamedTextColor.RED, Msg.INTERNAL_ERROR));
            }
            later(sender, out);
        });
    }

    private void export(CommandSender sender) {
        if (!running(sender)) {
            return;
        }
        UmcpCore core = plugin.core();
        String who = actor(sender);
        plugin.async(() -> {
            List<Component> out = new ArrayList<>();
            try {
                java.nio.file.Path file = core.exportConnectionInfo(who);
                out.add(line(NamedTextColor.GREEN, Msg.EXPORT_DONE, file.getFileName().toString(),
                        core.settings().revealWindowSeconds));
            } catch (UmcpCore.ExportException e) {
                out.add(line(NamedTextColor.RED, Msg.EXPORT_FAILED, Args.cleanText(e.getMessage(), 300)));
            } catch (RuntimeException e) {
                plugin.logger().error("Export failed", e);
                out.add(line(NamedTextColor.RED, Msg.INTERNAL_ERROR));
            }
            later(sender, out);
        });
    }

    // ============================================================================================ restart / test / sessions

    private void restart(CommandSender sender) {
        sender.sendMessage(line(NamedTextColor.YELLOW, Msg.RESTART_RUNNING));
        String who = actor(sender);
        plugin.async(() -> {
            List<Component> out = new ArrayList<>();
            try {
                UmcpPlugin.RestartOutcome r = plugin.reloadAndRestart();
                audit(sender, "restart", Map.of("ok", r.ok(), "refused", r.badConfig() != null));
                if (r.badConfig() != null) {
                    out.add(line(NamedTextColor.RED, Msg.RESTART_BAD_CONFIG, Args.cleanText(r.badConfig(), 400)));
                } else {
                    for (String warning : r.warnings()) {
                        out.add(line(NamedTextColor.YELLOW, Msg.CONFIG_WARNING, Args.cleanText(warning, 300)));
                    }
                    if (r.ok()) {
                        out.add(line(NamedTextColor.GREEN, Msg.RESTART_DONE, r.listening()));
                    } else {
                        out.add(line(NamedTextColor.RED, Msg.RESTART_FAILED,
                                Args.cleanText(String.join("; ", r.errors()), 400)));
                    }
                }
            } catch (RuntimeException e) {
                plugin.logger().error("Restart by " + who + " failed", e);
                out.add(line(NamedTextColor.RED, Msg.INTERNAL_ERROR));
            }
            later(sender, out);
        });
    }

    private void selfTest(CommandSender sender) {
        if (!running(sender)) {
            return;
        }
        sender.sendMessage(line(NamedTextColor.YELLOW, Msg.TEST_RUNNING));
        UmcpCore core = plugin.core();
        plugin.async(() -> {
            List<Component> out = new ArrayList<>();
            try {
                int pass = 0;
                int warn = 0;
                int fail = 0;
                for (SelfTest.Check check : core.selfTest()) {
                    NamedTextColor color;
                    String tag;
                    switch (check.level()) {
                        case PASS:
                            pass++;
                            color = NamedTextColor.GREEN;
                            tag = "[PASS]";
                            break;
                        case WARN:
                            warn++;
                            color = NamedTextColor.YELLOW;
                            tag = "[WARN]";
                            break;
                        case FAIL:
                            fail++;
                            color = NamedTextColor.RED;
                            tag = "[FAIL]";
                            break;
                        default:
                            color = NamedTextColor.GRAY;
                            tag = "[INFO]";
                            break;
                    }
                    out.add(line(color, Msg.TEST_LINE, tag, check.id(), Args.cleanText(check.detail(), 300)));
                }
                out.add(line(fail == 0 ? NamedTextColor.GREEN : NamedTextColor.RED, Msg.TEST_SUMMARY, pass, warn, fail));
            } catch (RuntimeException e) {
                plugin.logger().error("Self-test failed", e);
                out.add(line(NamedTextColor.RED, Msg.INTERNAL_ERROR));
            }
            later(sender, out);
        });
    }

    private void sessions(CommandSender sender) {
        UmcpCore core = plugin.core();
        List<SessionManager.Session> all = core.sessions().snapshot();
        List<Component> out = new ArrayList<>();
        if (all.isEmpty()) {
            out.add(line(NamedTextColor.GRAY, Msg.SESSIONS_NONE));
        } else {
            Instant now = core.clock().instant();
            out.add(line(NamedTextColor.GOLD, Msg.SESSIONS_HEADER, all.size()));
            for (SessionManager.Session s : all) {
                String client = Args.cleanText(s.clientName() + (s.clientVersion() == null || s.clientVersion().isBlank()
                        ? "" : " " + s.clientVersion()), 60);
                out.add(line(NamedTextColor.WHITE, Msg.SESSIONS_ITEM, client, Args.cleanText(s.clientIp(), 45),
                        Fmt.shortId(s.id()), Fmt.duration(Duration.between(s.createdAt(), now)),
                        Fmt.duration(Duration.between(s.lastSeen(), now)), yesNo(s.streaming())));
            }
        }
        sendAll(sender, out);
    }

    // ============================================================================================ approvals (external MCP clients)

    private void pending(CommandSender sender) {
        UmcpCore core = plugin.core();
        Instant now = core.clock().instant();
        List<Component> out = new ArrayList<>();
        for (PendingActionManager.Pending p : core.pending().list()) {
            if (p.status() != PendingActionManager.Status.PENDING) {
                continue;
            }
            if (out.isEmpty()) {
                out.add(line(NamedTextColor.GOLD, Msg.PENDING_HEADER));
            }
            out.add(line(NamedTextColor.WHITE, Msg.PENDING_ITEM, Args.cleanText(p.id(), 16),
                    Args.cleanText(p.tool(), 64), Args.cleanText(p.origin(), 80),
                    Args.cleanText(p.argsPreview(), 160), Math.max(0, Duration.between(now, p.expires()).getSeconds())));
        }
        if (out.isEmpty()) {
            out.add(line(NamedTextColor.GRAY, Msg.PENDING_NONE));
        }
        sendAll(sender, out);
    }

    private void decide(CommandSender sender, String id, boolean approve) {
        UmcpCore core = plugin.core();
        String who = actor(sender);
        PendingActionManager.Pending p = approve ? core.pending().approve(id, who) : core.pending().deny(id, who);
        String shown = Args.cleanText(id, 16);
        if (p == null) {
            sender.sendMessage(line(NamedTextColor.RED, Msg.APPROVAL_UNKNOWN, shown));
            return;
        }
        audit(sender, approve ? "approve" : "deny", Map.of("id", p.id(), "tool", p.tool()));
        sender.sendMessage(approve
                ? line(NamedTextColor.GREEN, Msg.CONFIRM_OK, p.id())
                : line(NamedTextColor.YELLOW, Msg.DENY_OK, p.id()));
    }

    // ============================================================================================ /umcp chat

    private void chat(CommandSender sender, Cmd.Parsed p) {
        ChatService chat = plugin.chat();
        switch (p.chat()) {
            case INFO:
                chatInfo(sender, chat);
                break;
            case STATUS:
                chatProbe(sender, chat);
                break;
            case ON:
            case OFF:
                chatSwitch(sender, chat, p.chat() == Cmd.ChatAction.ON);
                break;
            case CLEAR:
                chatClear(sender, chat, p.arg());
                break;
            case PROVIDER:
                chatProvider(sender, chat, p.arg());
                break;
            default:
                sender.sendMessage(line(NamedTextColor.RED, Msg.CHAT_USAGE));
                break;
        }
    }

    private void chatInfo(CommandSender sender, ChatService chat) {
        List<Component> out = new ArrayList<>();
        if (sender instanceof Player player) {
            out.add(line(NamedTextColor.WHITE, Msg.CHAT_PLAYER_STATUS, onOff(chat.enabled()), chat.settings().prefix,
                    chat.historyExchanges(player.getUniqueId().toString())));
        }
        if (!(sender instanceof Player) || sender.hasPermission(Perm.CHAT_ADMIN)) {
            out.addAll(chatStatusLines(chat.status()));
        }
        sendAll(sender, out);
    }

    /** {@code /umcp chat status}: the same lines, then a real request to the provider's model-listing endpoint. */
    private void chatProbe(CommandSender sender, ChatService chat) {
        List<Component> out = new ArrayList<>(chatStatusLines(chat.status()));
        String provider = chat.providerId();
        if (provider.isEmpty()) {
            sendAll(sender, out);
            return;
        }
        out.add(line(NamedTextColor.YELLOW, Msg.CHAT_PROBE_RUNNING, Args.cleanText(provider, 40)));
        sendAll(sender, out);
        chat.probe(null).whenComplete((result, error) -> {
            List<Component> done = new ArrayList<>();
            if (error != null || result == null) {
                done.add(line(NamedTextColor.RED, Msg.CHAT_PROBE_FAIL, Msg.INTERNAL_ERROR.text(plugin.language())));
            } else {
                AiProvider.ProbeResult r = result;
                String text = Args.cleanText(r.message(), 240);
                done.add(r.ok() ? line(NamedTextColor.GREEN, Msg.CHAT_PROBE_OK, text)
                        : line(NamedTextColor.RED, Msg.CHAT_PROBE_FAIL, text));
            }
            later(sender, done);
        });
    }

    private void chatSwitch(CommandSender sender, ChatService chat, boolean on) {
        chat.setEnabled(on);
        audit(sender, on ? "chat-on" : "chat-off", Map.of());
        List<Component> out = new ArrayList<>();
        out.add(line(NamedTextColor.GREEN, on ? Msg.CHAT_ON_DONE : Msg.CHAT_OFF_DONE));
        if (on) {
            String problem = chat.status().problem();
            if (problem != null) {
                out.add(line(NamedTextColor.YELLOW, Msg.STATUS_CHAT_PROBLEM, Args.cleanText(problem, 200)));
            }
        }
        sendAll(sender, out);
        saveChatSetting(sender, "chat.enabled", on);
    }

    private void chatProvider(CommandSender sender, ChatService chat, String id) {
        if (id == null) {
            sender.sendMessage(line(NamedTextColor.WHITE, Msg.CHAT_PROVIDER_CURRENT, orDash(chat.providerId()),
                    String.join(", ", chat.settings().providerIds())));
            return;
        }
        String problem = chat.selectProvider(id);
        if (problem != null) {
            sender.sendMessage(line(NamedTextColor.RED, Msg.CHAT_PROVIDER_UNKNOWN, Args.cleanText(problem, 200)));
            return;
        }
        audit(sender, "chat-provider", Map.of("provider", Args.cleanText(id, 40)));
        sender.sendMessage(line(NamedTextColor.GREEN, Msg.CHAT_PROVIDER_SET, Args.cleanText(chat.providerId(), 40)));
        saveChatSetting(sender, "chat.provider", chat.providerId());
    }

    private void chatClear(CommandSender sender, ChatService chat, String target) {
        if (target == null) {
            if (!(sender instanceof Player player)) {
                sender.sendMessage(line(NamedTextColor.RED, Msg.CHAT_USAGE));
                return;
            }
            boolean had = chat.clearHistory(player.getUniqueId().toString());
            sender.sendMessage(had ? line(NamedTextColor.GREEN, Msg.CHAT_CLEARED_OWN)
                    : line(NamedTextColor.GRAY, Msg.CHAT_CLEARED_NONE));
            return;
        }
        if (target.equalsIgnoreCase("all")) {
            int n = chat.clearAllHistory();
            audit(sender, "chat-clear-all", Map.of("conversations", n));
            sender.sendMessage(line(NamedTextColor.GREEN, Msg.CHAT_CLEARED_ALL, n));
            return;
        }
        Player other = plugin.getServer().getPlayerExact(target);
        if (other == null) {
            sender.sendMessage(line(NamedTextColor.RED, Msg.CHAT_NO_SUCH_PLAYER, Args.cleanText(target, 32)));
            return;
        }
        chat.clearHistory(other.getUniqueId().toString());
        audit(sender, "chat-clear-player", Map.of("player", other.getName()));
        sender.sendMessage(line(NamedTextColor.GREEN, Msg.CHAT_CLEARED_PLAYER, other.getName()));
    }

    /** Writes one setting to config.yml on a worker thread; tells the sender if that failed. */
    private void saveChatSetting(CommandSender sender, String path, Object value) {
        plugin.async(() -> {
            try {
                plugin.store().update(Map.of(path, value));
            } catch (IOException | InvalidConfigurationException e) {
                plugin.logger().error("config.yml could not be saved", e);
                later(sender, List.of(line(NamedTextColor.YELLOW, Msg.CHAT_SAVE_FAILED,
                        e.getClass().getSimpleName())));
            }
        });
    }
}
