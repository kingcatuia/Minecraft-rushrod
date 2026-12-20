package vn.uiacat.umcp.core.mcp;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import vn.uiacat.umcp.core.auth.CredentialService;
import vn.uiacat.umcp.core.auth.CredentialSet;
import vn.uiacat.umcp.core.auth.Secrets;
import vn.uiacat.umcp.core.json.Json;

/**
 * Human-in-the-loop approvals for high-impact tool calls made by external MCP clients. (In-game AI chat does not use
 * approvals: it runs tools directly, within the permissions it has been given.)
 *
 * <p>Flow: the AI calls a tool whose group requires confirmation -> a pending action with a short code is created
 * and admins are told -> an admin runs {@code /umcp confirm <code>} (or {@code deny}) in game -> the AI calls the tool
 * again with {@code confirmation_id}. An approval is single-use, bound to the exact tool and arguments, expires, and
 * dies when credentials change.
 */
public final class PendingActionManager implements CredentialService.Listener {

    public enum Status { PENDING, APPROVED, DENIED }

    public enum ConsumeResult { OK, UNKNOWN, NOT_APPROVED_YET, DENIED, EXPIRED, MISMATCH }

    public static final class Pending {
        private final String id;
        private final String tool;
        private final String group;
        private final String argsHash;
        private final String argsPreview;
        private final String origin;
        private final long generation;
        private final Instant created;
        private final Instant expires;
        private volatile Status status = Status.PENDING;
        private volatile String decidedBy;

        private Pending(String id, String tool, String group, String argsHash, String argsPreview, String origin,
                        long generation, Instant created, Instant expires) {
            this.id = id;
            this.tool = tool;
            this.group = group;
            this.argsHash = argsHash;
            this.argsPreview = argsPreview;
            this.origin = origin;
            this.generation = generation;
            this.created = created;
            this.expires = expires;
        }

        public String id() {
            return id;
        }

        public String tool() {
            return tool;
        }

        public String group() {
            return group;
        }

        public String argsPreview() {
            return argsPreview;
        }

        public String origin() {
            return origin;
        }

        public Instant created() {
            return created;
        }

        public Instant expires() {
            return expires;
        }

        public Status status() {
            return status;
        }

        public String decidedBy() {
            return decidedBy;
        }
    }

    /** Result of {@link #request}. */
    public record Requested(Pending pending, boolean created, boolean tooMany) {
    }

    private final Clock clock;
    private volatile Duration ttl = Duration.ofSeconds(180);
    private volatile int maxPending = 10;
    private final ConcurrentHashMap<String, Pending> byId = new ConcurrentHashMap<>();

    public PendingActionManager(Clock clock) {
        this.clock = clock;
    }

    public void configure(Duration ttl, int maxPending) {
        this.ttl = ttl;
        this.maxPending = maxPending;
    }

    public Duration ttl() {
        return ttl;
    }

    public static String hashArguments(java.util.Map<String, Object> arguments) {
        return Secrets.sha256Hex(Json.write(arguments));
    }

    /** Creates a pending action, or returns the existing identical one (so a re-asking AI does not spam admins). */
    public synchronized Requested request(String tool, String group, java.util.Map<String, Object> arguments,
                                          String preview, String origin, long generation) {
        sweep();
        String hash = hashArguments(arguments);
        for (Pending p : byId.values()) {
            if (p.status == Status.PENDING && p.tool.equals(tool) && p.argsHash.equals(hash)
                    && p.generation == generation) {
                return new Requested(p, false, false);
            }
        }
        int open = 0;
        for (Pending p : byId.values()) {
            if (p.status == Status.PENDING) {
                open++;
            }
        }
        if (open >= maxPending) {
            return new Requested(null, false, true);
        }
        String id;
        do {
            id = Secrets.newShortCode(6);
        } while (byId.containsKey(id));
        Instant now = clock.instant();
        Pending p = new Pending(id, tool, group, hash, preview, origin, generation, now, now.plus(ttl));
        byId.put(id, p);
        return new Requested(p, true, false);
    }

    public synchronized Pending find(String id) {
        sweep();
        return id == null ? null : byId.get(normalize(id));
    }

    /** @return the action if it was still pending, otherwise {@code null} */
    public synchronized Pending approve(String id, String actor) {
        return decide(id, actor, Status.APPROVED);
    }

    public synchronized Pending deny(String id, String actor) {
        return decide(id, actor, Status.DENIED);
    }

    private Pending decide(String id, String actor, Status status) {
        sweep();
        Pending p = id == null ? null : byId.get(normalize(id));
        if (p == null || p.status != Status.PENDING) {
            return null;
        }
        p.status = status;
        p.decidedBy = actor;
        return p;
    }

    /** Checks and (if approved) consumes an approval. Each approval works exactly once. */
    public synchronized ConsumeResult consume(String id, String tool, String argsHash, long generation) {
        Pending p = id == null ? null : byId.get(normalize(id));
        if (p == null) {
            return ConsumeResult.UNKNOWN;
        }
        if (!clock.instant().isBefore(p.expires)) {
            byId.remove(p.id);
            return ConsumeResult.EXPIRED;
        }
        if (p.generation != generation) {
            byId.remove(p.id);
            return ConsumeResult.UNKNOWN;
        }
        if (!p.tool.equals(tool) || !p.argsHash.equals(argsHash)) {
            return ConsumeResult.MISMATCH;
        }
        switch (p.status) {
            case PENDING:
                return ConsumeResult.NOT_APPROVED_YET;
            case DENIED:
                byId.remove(p.id);
                return ConsumeResult.DENIED;
            default:
                byId.remove(p.id);
                return ConsumeResult.OK;
        }
    }

    public synchronized List<Pending> list() {
        sweep();
        List<Pending> out = new ArrayList<>(byId.values());
        out.sort(Comparator.comparing(Pending::created));
        return out;
    }

    public synchronized void clear() {
        byId.clear();
    }

    public synchronized void sweep() {
        Instant now = clock.instant();
        byId.values().removeIf(p -> !now.isBefore(p.expires.plusSeconds(60)));
    }

    @Override
    public void credentialsChanged(CredentialSet previous, CredentialSet current, String reason) {
        clear();
    }

    private static String normalize(String id) {
        return id.trim().toUpperCase(java.util.Locale.ROOT);
    }
}
