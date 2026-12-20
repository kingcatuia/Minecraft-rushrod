package vn.uiacat.umcp.paper.chat;

import java.util.UUID;
import org.bukkit.plugin.Plugin;
import vn.uiacat.umcp.core.UmcpCore;
import vn.uiacat.umcp.core.chat.ChatService;

/** What the in-game chat classes need from the plugin, so they do not depend on the plugin class itself. */
public interface ChatHost {
    Plugin plugin();

    UmcpCore core();

    ChatService chat();

    /** {@code vi} or {@code en}: the language of every message the plugin shows. */
    String language();

    /** Is this player online right now? Safe to call from any thread. */
    boolean isOnline(UUID id);

    /** Runs the task on the server's main thread (at once if already there). Silently drops it while the plugin stops. */
    void sync(Runnable task);

    void warn(String message);
}
