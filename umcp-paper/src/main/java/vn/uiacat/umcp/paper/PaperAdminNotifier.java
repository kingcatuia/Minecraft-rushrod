package vn.uiacat.umcp.paper;

import java.util.concurrent.TimeUnit;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.entity.Player;
import vn.uiacat.umcp.core.spi.AdminNotifier;
import vn.uiacat.umcp.paper.tools.Args;

/**
 * Tells the admins who are online that an external MCP client waits for approval, or that something security-relevant
 * happened. Every text that came from outside (tool name, client name, argument preview) is cleaned first: it can hold
 * colour codes, line breaks or look-alike characters meant to make a request look harmless.
 *
 * <p>The buttons only <em>suggest</em> the command: nothing is approved until the admin presses Enter.
 */
final class PaperAdminNotifier implements AdminNotifier {
    private final UmcpPlugin plugin;
    private final Throttle alerts = new Throttle(TimeUnit.SECONDS.toNanos(10), System::nanoTime);

    PaperAdminNotifier(UmcpPlugin plugin) {
        this.plugin = plugin;
    }

    @Override
    public void confirmationRequested(String id, String tool, String preview, String origin, long expiresInSeconds) {
        String lang = plugin.language();
        String safeId = Args.cleanText(id, 16);
        String safeTool = Args.cleanText(tool, 64);
        String safeOrigin = Args.cleanText(origin, 80);
        String safePreview = Args.cleanText(preview, 200);
        plugin.logInfo(Msg.LOG_APPROVAL.text(lang, safeId, safeTool, safeOrigin));
        plugin.sync(() -> {
            String approve = "/umcp confirm " + safeId;
            String deny = "/umcp deny " + safeId;
            Component title = Say.line(NamedTextColor.YELLOW, Msg.NOTIFY_TITLE.text(lang));
            Component body = Say.line(NamedTextColor.WHITE, Msg.NOTIFY_BODY.text(lang, safeTool, safeOrigin, safePreview));
            Component buttons = Say.row(
                    Say.suggestButton(Msg.NOTIFY_APPROVE.text(lang), NamedTextColor.GREEN, approve,
                            Msg.NOTIFY_HOVER.text(lang, approve)),
                    Say.suggestButton(Msg.NOTIFY_DENY.text(lang), NamedTextColor.RED, deny,
                            Msg.NOTIFY_HOVER.text(lang, deny)));
            Component expires = Say.line(NamedTextColor.GRAY,
                    Msg.NOTIFY_EXPIRES.text(lang, safeId, expiresInSeconds));
            for (Player p : plugin.getServer().getOnlinePlayers()) {
                if (p.hasPermission(Perm.CONFIRM)) {
                    p.sendMessage(title);
                    p.sendMessage(body);
                    p.sendMessage(buttons);
                    p.sendMessage(expires);
                }
            }
        });
    }

    @Override
    public void securityAlert(String message) {
        String lang = plugin.language();
        String text = Msg.ALERT.text(lang, Args.cleanText(message, 200));
        plugin.logWarn(text);
        if (!alerts.tryAcquire()) {
            return; // the console has it; the chat is not flooded
        }
        plugin.sync(() -> {
            Component line = Say.line(NamedTextColor.RED, text);
            for (Player p : plugin.getServer().getOnlinePlayers()) {
                if (p.hasPermission(Perm.ADMIN)) {
                    p.sendMessage(line);
                }
            }
        });
    }
}
