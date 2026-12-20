package vn.uiacat.umcp.paper.chat;

import io.papermc.paper.event.player.AsyncChatEvent;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.entity.Player;
import org.bukkit.event.Listener;
import vn.uiacat.umcp.core.UmcpCore;
import vn.uiacat.umcp.core.chat.ChatService;
import vn.uiacat.umcp.core.chat.ChatSettings;
import vn.uiacat.umcp.core.mcp.McpEngine;
import vn.uiacat.umcp.paper.Msg;
import vn.uiacat.umcp.paper.Perm;
import vn.uiacat.umcp.paper.Say;
import vn.uiacat.umcp.paper.tools.Args;

/**
 * Turns a chat line that starts with the AI prefix ({@code @ai} by default) into an AI request. Every other message,
 * and every message while AI chat is off, is left alone and behaves as normal chat.
 *
 * <p>The chat event is asynchronous, so all this does there is recognise the prefix and cancel the message (it belongs
 * to the AI from then on and is not shown to others, relayed to Discord or written to chat logs). Everything else
 * happens on the main thread, where permissions can be read safely.
 *
 * <p>The plugin registers this listener itself, at the priority set in config.yml ({@code chat.listener-priority}).
 */
public final class ChatListener implements Listener {
    private final ChatHost host;

    public ChatListener(ChatHost host) {
        this.host = host;
    }

    /** Called on the asynchronous chat thread. */
    public void handle(AsyncChatEvent event) {
        ChatService chat = host.chat();
        if (chat == null || !chat.enabled()) {
            return; // inert while AI chat is off: "@ai" is then just text
        }
        String text = PlainTextComponentSerializer.plainText().serialize(event.message());
        String prompt = chat.settings().extractPrompt(text);
        if (prompt == null) {
            return;
        }
        event.setCancelled(true);
        Player player = event.getPlayer();
        UUID id = player.getUniqueId();
        String name = player.getName();
        host.sync(() -> start(id, name, prompt, text));
    }

    /** Main thread. */
    private void start(UUID id, String name, String prompt, String original) {
        Player player = host.plugin().getServer().getPlayer(id);
        if (player == null || !player.isOnline()) {
            return;
        }
        String lang = host.language();
        if (!player.hasPermission(Perm.CHAT_USE)) {
            player.sendMessage(Say.aiProblem(Msg.CHAT_NO_PERMISSION.text(lang)));
            return;
        }
        UmcpCore core = host.core();
        ChatService chat = host.chat();
        if (core.state() != UmcpCore.State.RUNNING) {
            player.sendMessage(Say.aiProblem(Msg.CHAT_SERVICE_DOWN.text(lang)));
            return;
        }
        // Frozen now: a permission taken away while the request runs does not change what this request may do,
        // and a permission given later does not widen it.
        McpEngine.ToolAccess access = ChatAccess.snapshot(ChatAccess.knownGroups(core.tools()), player::hasPermission);
        ChatService.Submission submission = chat.submit(new ChatService.Request(id.toString(), name, prompt,
                new PaperChatSink(host, id, name), access));
        ChatSettings settings = chat.settings();
        if (!submission.accepted()) {
            reject(player, submission, settings.prefix, lang);
            return;
        }
        if (settings.echoPrompt) {
            Component echo = Say.echo(name, original);
            if (settings.publicReplies) {
                host.plugin().getServer().broadcast(echo);
            } else {
                player.sendMessage(echo);
            }
        }
    }

    private void reject(Player player, ChatService.Submission submission, String prefix, String lang) {
        Msg message = ChatAccess.rejection(submission.outcome());
        Object[] args;
        switch (submission.outcome()) {
            case COOLDOWN:
            case RATE_LIMITED:
                args = new Object[] {Math.max(1, submission.retryAfterSeconds())};
                break;
            case TOO_LONG:
                args = new Object[] {submission.detail()};
                break;
            case EMPTY:
                args = new Object[] {prefix};
                break;
            case NOT_CONFIGURED:
                // Players only learn that it is not set up; the reason (which key is missing...) is for admins.
                if (player.hasPermission(Perm.CHAT_ADMIN)) {
                    message = Msg.CHAT_NOT_READY_ADMIN;
                    args = new Object[] {Args.cleanText(submission.detail(), 200)};
                } else {
                    args = new Object[0];
                }
                break;
            default:
                args = new Object[0];
                break;
        }
        player.sendMessage(Say.aiProblem(message.text(lang, args)));
    }
}
