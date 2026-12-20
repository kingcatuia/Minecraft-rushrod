package vn.uiacat.umcp.core.chat;

import java.time.Clock;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import vn.uiacat.umcp.core.Text;
import vn.uiacat.umcp.core.chat.provider.AiProvider;

/**
 * Per-player conversation history, in memory only. A player's history can only be read by that player's own
 * requests (keyed by player id; there is no way to list or read another player's conversation), it is bounded
 * in turns and characters, expires when idle, and holds text only: no tool calls, no tool results, no credentials.
 */
public final class ConversationStore {
    private record Exchange(String user, String assistant) {
        int chars() {
            return user.length() + assistant.length();
        }
    }

    private static final class Conversation {
        final Deque<Exchange> exchanges = new ArrayDeque<>();
        long lastUsedMillis;
    }

    private final Clock clock;
    private final Map<String, Conversation> conversations = new HashMap<>();
    private int maxTurns = 8;
    private int maxChars = 8000;
    private Duration idle = Duration.ofMinutes(30);

    public ConversationStore(Clock clock) {
        this.clock = clock;
    }

    public synchronized void configure(int maxTurns, int maxChars, Duration idle) {
        this.maxTurns = maxTurns;
        this.maxChars = maxChars;
        this.idle = idle;
        for (Iterator<Conversation> it = conversations.values().iterator(); it.hasNext(); ) {
            Conversation c = it.next();
            trim(c);
            if (c.exchanges.isEmpty()) {
                it.remove(); // history turned off (or emptied): nothing left to keep
            }
        }
    }

    /** The player's history, oldest first, as alternating user/assistant turns. */
    public synchronized List<AiProvider.Turn> turns(String playerId) {
        Conversation c = conversations.get(playerId);
        if (c == null) {
            return List.of();
        }
        if (expired(c)) {
            conversations.remove(playerId);
            return List.of();
        }
        List<AiProvider.Turn> out = new ArrayList<>();
        for (Exchange e : c.exchanges) {
            out.add(new AiProvider.Turn(true, e.user()));
            out.add(new AiProvider.Turn(false, e.assistant()));
        }
        return out;
    }

    /** Records one finished exchange. Does nothing when history is turned off ({@code max-turns: 0}). */
    public synchronized void append(String playerId, String user, String assistant) {
        if (maxTurns <= 0) {
            return;
        }
        Conversation c = conversations.computeIfAbsent(playerId, k -> new Conversation());
        if (expired(c)) {
            c.exchanges.clear();
        }
        c.exchanges.addLast(new Exchange(user, assistant));
        c.lastUsedMillis = clock.millis();
        trim(c);
    }

    private void trim(Conversation c) {
        while (c.exchanges.size() > maxTurns) {
            c.exchanges.removeFirst();
        }
        while (c.exchanges.size() > 1 && total(c) > maxChars) {
            c.exchanges.removeFirst();
        }
        if (c.exchanges.size() == 1 && total(c) > maxChars) {
            Exchange only = c.exchanges.removeFirst();
            String user = Text.cut(only.user(), maxChars / 2);
            int room = Math.max(0, maxChars - user.length());
            c.exchanges.addLast(new Exchange(user, Text.cut(only.assistant(), room)));
        }
    }

    private int total(Conversation c) {
        int n = 0;
        for (Exchange e : c.exchanges) {
            n += e.chars();
        }
        return n;
    }

    private boolean expired(Conversation c) {
        return clock.millis() - c.lastUsedMillis > idle.toMillis();
    }

    /** @return whether there was anything to clear */
    public synchronized boolean clear(String playerId) {
        return conversations.remove(playerId) != null;
    }

    public synchronized int clearAll() {
        int n = conversations.size();
        conversations.clear();
        return n;
    }

    /** Drops conversations that were idle for too long. */
    public synchronized int sweep() {
        int removed = 0;
        for (Iterator<Conversation> it = conversations.values().iterator(); it.hasNext(); ) {
            if (expired(it.next())) {
                it.remove();
                removed++;
            }
        }
        return removed;
    }

    public synchronized int conversations() {
        return conversations.size();
    }

    public synchronized int exchanges(String playerId) {
        Conversation c = conversations.get(playerId);
        return c == null || expired(c) ? 0 : c.exchanges.size();
    }
}
