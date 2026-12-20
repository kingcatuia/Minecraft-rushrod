package vn.uiacat.umcp.paper.chat;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import org.bukkit.entity.Player;
import vn.uiacat.umcp.core.chat.ChatFailure;
import vn.uiacat.umcp.core.chat.ChatFormatter;
import vn.uiacat.umcp.core.chat.ChatSink;
import vn.uiacat.umcp.paper.Msg;
import vn.uiacat.umcp.paper.Perm;
import vn.uiacat.umcp.paper.Say;
import vn.uiacat.umcp.paper.tools.Args;

/**
 * Shows one AI request to one player. The core calls it from worker threads, so every method hops to the main thread
 * before it touches a player, and every method copes with a player who has left in the meantime.
 *
 * <p>What the player sees: a first line saying the AI is working, then action-bar updates (thinking, running a tool),
 * then the answer. The answer is plain text, one component per line: nothing the AI wrote is parsed as markup, so it
 * cannot add click actions, hover text or colours of its own. A failure goes to the player alone; the technical
 * detail only to players who administer the AI chat, and always to the server log.
 */
public final class PaperChatSink implements ChatSink {
    private final ChatHost host;
    private final UUID playerId;
    private final String playerName;

    // touched on the main thread only
    private boolean announced;
    private final Set<String> toolsUsed = new LinkedHashSet<>();

    public PaperChatSink(ChatHost host, UUID playerId, String playerName) {
        this.host = host;
        this.playerId = playerId;
        this.playerName = playerName;
    }

    @Override
    public void progress(Phase phase, String detail) {
        host.sync(() -> {
            String tool = phase == Phase.TOOL ? Args.cleanText(detail, 64) : "";
            if (!tool.isEmpty()) {
                toolsUsed.add(tool);
            }
            if (!host.chat().settings().showProgress) {
                return;
            }
            Player player = player();
            if (player == null) {
                return;
            }
            String lang = host.language();
            if (!announced) {
                announced = true;
                player.sendMessage(Say.aiNote(Msg.CHAT_WORKING.text(lang)));
                return;
            }
            player.sendActionBar(Say.bar(tool.isEmpty()
                    ? Msg.CHAT_THINKING.text(lang)
                    : Msg.CHAT_RUNNING_TOOL.text(lang, tool)));
        });
    }

    @Override
    public void reply(ChatFormatter.Formatted reply, boolean stepLimited) {
        host.sync(() -> {
            Player player = player();
            if (player == null) {
                return;
            }
            String lang = host.language();
            List<Component> out = new ArrayList<>();
            for (String line : reply.lines()) {
                out.add(Say.aiLine(line));
            }
            if (!toolsUsed.isEmpty()) {
                out.add(Say.aiNote(Msg.CHAT_TOOLS_USED.text(lang, String.join(", ", toolsUsed))));
            }
            if (reply.truncated()) {
                out.add(Say.aiNote(Msg.CHAT_TRUNCATED.text(lang)));
            }
            if (stepLimited) {
                out.add(Say.aiNote(Msg.CHAT_STEP_LIMITED.text(lang)));
            }
            if (host.chat().settings().publicReplies) {
                for (Component line : out) {
                    host.plugin().getServer().broadcast(line);
                }
            } else {
                for (Component line : out) {
                    player.sendMessage(line);
                }
            }
            player.sendActionBar(Component.empty());
        });
    }

    @Override
    public void failure(ChatFailure kind, String detail) {
        String safeDetail = Args.cleanText(detail, 160);
        host.warn(Msg.LOG_CHAT_FAILURE.text(host.language(), playerName,
                safeDetail.isEmpty() ? kind.name() : kind.name() + ": " + safeDetail));
        host.sync(() -> {
            Player player = player();
            if (player == null) {
                return;
            }
            String lang = host.language();
            String text = ChatAccess.failure(kind).text(lang);
            if (!safeDetail.isEmpty() && player.hasPermission(Perm.CHAT_ADMIN)) {
                text = Msg.FAIL_DETAIL.text(lang, text, safeDetail);
            }
            player.sendMessage(Say.aiProblem(text));
            player.sendActionBar(Component.empty());
        });
    }

    @Override
    public boolean online() {
        return host.isOnline(playerId);
    }

    /** The player if still online. Main thread only. */
    private Player player() {
        Player player = host.plugin().getServer().getPlayer(playerId);
        return player != null && player.isOnline() ? player : null;
    }
}
