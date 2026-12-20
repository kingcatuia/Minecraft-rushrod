package vn.uiacat.umcp.core.mcp;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import vn.uiacat.umcp.core.Metrics;
import vn.uiacat.umcp.core.auth.CredentialSet;
import vn.uiacat.umcp.core.auth.CredentialService;
import vn.uiacat.umcp.core.auth.Secrets;

/**
 * MCP sessions of the handshake era ({@code Mcp-Session-Id}, or the legacy SSE {@code sessionId}). A session is
 * bound to the credential generation it was created under, so when credentials change every session of an older
 * generation is dead - it is removed here, its SSE stream is closed, and even a stale reference is rejected by
 * {@link #get}.
 */
public final class SessionManager implements CredentialService.Listener {

    public static final class Session {
        private final String id;
        private final long generation;
        private volatile String protocolVersion;
        private volatile String clientName;
        private volatile String clientVersion;
        private final String clientIp;
        private final Instant createdAt;
        private volatile Instant lastSeen;
        private volatile boolean initialized;
        private volatile SseSink sink;

        private Session(String id, long generation, String protocolVersion, String clientName, String clientVersion,
                        String clientIp, Instant now) {
            this.id = id;
            this.generation = generation;
            this.protocolVersion = protocolVersion;
            this.clientName = clientName;
            this.clientVersion = clientVersion;
            this.clientIp = clientIp;
            this.createdAt = now;
            this.lastSeen = now;
        }

        public String id() {
            return id;
        }

        public long generation() {
            return generation;
        }

        public String protocolVersion() {
            return protocolVersion;
        }

        public String clientName() {
            return clientName;
        }

        public String clientVersion() {
            return clientVersion;
        }

        public String clientIp() {
            return clientIp;
        }

        public Instant createdAt() {
            return createdAt;
        }

        public Instant lastSeen() {
            return lastSeen;
        }

        /** Records what the client said in {@code initialize} (used by the legacy SSE flow, where the session pre-exists). */
        public void negotiated(String version, String name, String clientVer) {
            this.protocolVersion = version;
            this.clientName = name;
            this.clientVersion = clientVer;
        }

        public boolean initialized() {
            return initialized;
        }

        public void markInitialized() {
            this.initialized = true;
        }

        public SseSink sink() {
            return sink;
        }

        public void attach(SseSink value) {
            this.sink = value;
        }

        public boolean streaming() {
            SseSink s = sink;
            return s != null && s.isOpen();
        }
    }

    private final Clock clock;
    private final Metrics metrics;
    private volatile Duration idleTimeout;
    private volatile int maxSessions;
    private final ConcurrentHashMap<String, Session> sessions = new ConcurrentHashMap<>();

    public SessionManager(Clock clock, Metrics metrics, Duration idleTimeout, int maxSessions) {
        this.clock = clock;
        this.metrics = metrics;
        this.idleTimeout = idleTimeout;
        this.maxSessions = maxSessions;
    }

    public void configure(Duration idleTimeout, int maxSessions) {
        this.idleTimeout = idleTimeout;
        this.maxSessions = maxSessions;
    }

    public Session create(long generation, String protocolVersion, String clientName, String clientVersion,
                          String clientIp) {
        evictIfFull();
        Session s = new Session(Secrets.newSessionId(), generation, protocolVersion, clientName, clientVersion,
                clientIp, clock.instant());
        sessions.put(s.id, s);
        metrics.sessionsCreated.increment();
        return s;
    }

    /**
     * @return the live session, or {@code null} if it is unknown, expired, terminated, or belongs to an older
     * credential generation than {@code currentGeneration}
     */
    public Session get(String id, long currentGeneration) {
        if (id == null) {
            return null;
        }
        Session s = sessions.get(id);
        if (s == null) {
            return null;
        }
        if (s.generation != currentGeneration) {
            remove(s, true);
            return null;
        }
        Instant now = clock.instant();
        if (!s.streaming() && Duration.between(s.lastSeen, now).compareTo(idleTimeout) > 0) {
            remove(s, false);
            return null;
        }
        s.lastSeen = now;
        return s;
    }

    public boolean terminate(String id) {
        Session s = sessions.get(id);
        if (s == null) {
            return false;
        }
        remove(s, false);
        return true;
    }

    /** Cuts every session (credential change, restart, shutdown). @return how many were cut. */
    public int invalidateAll() {
        int n = 0;
        for (Session s : new ArrayList<>(sessions.values())) {
            if (remove(s, true)) {
                n++;
            }
        }
        return n;
    }

    @Override
    public void credentialsChanged(CredentialSet previous, CredentialSet current, String reason) {
        invalidateAll();
    }

    public void sweep() {
        Instant now = clock.instant();
        for (Session s : new ArrayList<>(sessions.values())) {
            boolean dead = s.sink != null && !s.streaming();
            boolean idle = !s.streaming() && Duration.between(s.lastSeen, now).compareTo(idleTimeout) > 0;
            if (dead || idle) {
                remove(s, false);
            }
        }
    }

    public List<Session> snapshot() {
        List<Session> list = new ArrayList<>(sessions.values());
        list.sort(Comparator.comparing(Session::createdAt));
        return list;
    }

    public int count() {
        return sessions.size();
    }

    private boolean remove(Session s, boolean cut) {
        boolean removed = sessions.remove(s.id, s);
        SseSink sink = s.sink;
        if (sink != null) {
            sink.close();
        }
        if (removed && cut) {
            metrics.sessionsCut.increment();
        }
        return removed;
    }

    private void evictIfFull() {
        while (sessions.size() >= Math.max(1, maxSessions)) {
            Session oldest = null;
            for (Session s : sessions.values()) {
                if (oldest == null || s.lastSeen.isBefore(oldest.lastSeen)) {
                    oldest = s;
                }
            }
            if (oldest == null || !remove(oldest, false)) {
                break;
            }
        }
    }
}
