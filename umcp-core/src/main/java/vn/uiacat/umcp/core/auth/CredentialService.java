package vn.uiacat.umcp.core.auth;

import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import vn.uiacat.umcp.core.UmcpLogger;
import vn.uiacat.umcp.core.security.AuditLog;

/**
 * Owns the server's credentials: first-run creation, regenerate, revoke and per-request authentication.
 *
 * <p>Invariants that make "old credentials are dead" true:
 * <ol>
 *   <li>Every change is written to disk <b>before</b> it becomes the in-memory truth, so a restart can never
 *       resurrect revoked credentials, and a failed write leaves the old (still valid) credentials untouched.</li>
 *   <li>Every change bumps a {@code generation}. Requests and sessions are bound to the generation they were
 *       authenticated under; anything older is rejected even if a listener failed to run.</li>
 *   <li>Listeners (session manager, SSE streams, pending approvals) are invoked right after the swap and cut
 *       everything that belongs to an older generation.</li>
 * </ol>
 */
public final class CredentialService {

    /** Notified after every credential change (regenerate, revoke, endpoint-mode switch). */
    public interface Listener {
        void credentialsChanged(CredentialSet previous, CredentialSet current, String reason);
    }

    public record InitReport(boolean ok, boolean firstRun, boolean corruptFileMovedAside, String problem) {
    }

    /** Plaintext secrets kept in memory only for a short window so an admin can read them once. */
    public record Reveal(String token, String endpointId, long generation, Instant expiresAt) {
        @Override
        public String toString() {
            return "Reveal[hidden]";
        }
    }

    private final CredentialStore store;
    private final Clock clock;
    private final UmcpLogger log;
    private final AuditLog audit;
    private final List<Listener> listeners = new CopyOnWriteArrayList<>();
    private final Object lock = new Object();
    private volatile CredentialSet current;
    private volatile Reveal reveal;
    private volatile Duration revealWindow = Duration.ofMinutes(15);

    public CredentialService(CredentialStore store, Clock clock, UmcpLogger log, AuditLog audit,
                             EndpointMode initialMode) {
        this.store = store;
        this.clock = clock;
        this.log = log;
        this.audit = audit;
        this.current = CredentialSet.empty(initialMode, clock.instant());
    }

    public void addListener(Listener listener) {
        listeners.add(listener);
    }

    public void revealWindow(Duration window) {
        this.revealWindow = window;
    }

    public CredentialSet current() {
        return current;
    }

    public long generation() {
        return current.generation();
    }

    // ------------------------------------------------------------------ startup

    /**
     * Loads the stored credentials, or creates the first token and endpoint if none exist yet. If the configured
     * endpoint mode differs from the stored one, a new endpoint is created for the new mode. Revoked credentials
     * stay revoked across restarts.
     */
    public InitReport initialize(EndpointMode configuredMode) {
        synchronized (lock) {
            Instant now = clock.instant();
            CredentialSet loaded = null;
            boolean moved = false;
            try {
                loaded = store.load().orElse(null);
            } catch (CorruptCredentialsException e) {
                moved = true;
                log.warn("The credentials file was unreadable; it was moved aside and new credentials will be created.");
            } catch (IOException e) {
                current = CredentialSet.empty(configuredMode, now);
                return new InitReport(false, false, false, "cannot read the credentials file: " + e.getMessage());
            }

            if (loaded == null) {
                String token = Secrets.newToken();
                CredentialSet next = CredentialSet.empty(configuredMode, now).toBuilder()
                        .token(token, now)
                        .activateEndpoint(configuredMode == EndpointMode.DYNAMIC ? Secrets.newEndpointId() : null, now)
                        .build(now);
                try {
                    store.save(next);
                } catch (IOException e) {
                    current = CredentialSet.empty(configuredMode, now);
                    return new InitReport(false, true, moved, "cannot save the new credentials: " + e.getMessage());
                }
                current = next;
                reveal = new Reveal(token, next.endpointId(), next.generation(), now.plus(revealWindow));
                audit.record("credentials.created", Map.of("generation", next.generation(), "firstRun", true));
                return new InitReport(true, true, moved, null);
            }

            if (loaded.endpointMode() != configuredMode) {
                CredentialSet next = loaded.toBuilder().mode(configuredMode)
                        .activateEndpoint(configuredMode == EndpointMode.DYNAMIC ? Secrets.newEndpointId() : null, now)
                        .build(now);
                try {
                    store.save(next);
                } catch (IOException e) {
                    current = CredentialSet.empty(configuredMode, now);
                    return new InitReport(false, false, false,
                            "cannot save the credentials after an endpoint-mode change: " + e.getMessage());
                }
                current = next;
                reveal = new Reveal(null, next.endpointId(), next.generation(), now.plus(revealWindow));
                audit.record("credentials.endpoint-mode-changed",
                        Map.of("generation", next.generation(), "mode", configuredMode.id()));
                return new InitReport(true, false, false, null);
            }
            current = loaded;
            return new InitReport(true, false, false, null);
        }
    }

    /**
     * Applies a changed {@code auth.endpoint-mode} at runtime (config reload).
     *
     * @return the new endpoint info if the mode changed, otherwise {@code null}
     */
    public IssuedCredentials switchEndpointMode(EndpointMode mode, String actor) throws CredentialException {
        synchronized (lock) {
            CredentialSet old = current;
            if (old.endpointMode() == mode) {
                return null;
            }
            Instant now = clock.instant();
            CredentialSet next = old.toBuilder().mode(mode)
                    .activateEndpoint(mode == EndpointMode.DYNAMIC ? Secrets.newEndpointId() : null, now)
                    .build(now);
            commit(old, next, "endpoint-mode:" + mode.id(), actor);
            return new IssuedCredentials(next.generation(), null, null, next.endpointId(), true, now);
        }
    }

    // ------------------------------------------------------------------ rotate / revoke

    /**
     * Creates new secrets and invalidates the old ones immediately.
     * <ul>
     *   <li>{@code TOKEN}: new token.</li>
     *   <li>{@code ENDPOINT}: new random endpoint (dynamic mode); a fixed endpoint cannot change.</li>
     *   <li>{@code ALL}: new token, and a new endpoint when the endpoint is dynamic (or re-activates a revoked fixed one).</li>
     * </ul>
     */
    public IssuedCredentials regenerate(RotateScope scope, String actor) throws CredentialException {
        synchronized (lock) {
            CredentialSet old = current;
            Instant now = clock.instant();
            CredentialSet.Builder b = old.toBuilder();
            String newToken = null;
            boolean endpointChanged = false;

            if (scope == RotateScope.TOKEN || scope == RotateScope.ALL) {
                newToken = Secrets.newToken();
                b.token(newToken, now);
            }
            if (scope == RotateScope.ENDPOINT || scope == RotateScope.ALL) {
                if (old.endpointMode() == EndpointMode.DYNAMIC) {
                    b.activateEndpoint(Secrets.newEndpointId(), now);
                    endpointChanged = true;
                } else if (!old.hasEndpoint()) {
                    b.activateEndpoint(null, now);
                    endpointChanged = true;
                } else if (scope == RotateScope.ENDPOINT) {
                    throw new CredentialException(CredentialException.Code.ENDPOINT_IS_FIXED,
                            "the endpoint is fixed; only the token can be regenerated");
                }
            }
            CredentialSet next = b.build(now);
            commit(old, next, "regenerate:" + scope.name().toLowerCase(), actor);
            return new IssuedCredentials(next.generation(), newToken, newToken == null ? null : next.tokenHint(),
                    next.endpointId(), endpointChanged, now);
        }
    }

    /** Disables the token and/or the endpoint without creating replacements. All sessions are cut. */
    public void revoke(RotateScope scope, String actor) throws CredentialException {
        synchronized (lock) {
            CredentialSet old = current;
            Instant now = clock.instant();
            CredentialSet.Builder b = old.toBuilder();
            boolean any = false;
            if ((scope == RotateScope.TOKEN || scope == RotateScope.ALL) && old.hasToken()) {
                b.clearToken();
                any = true;
            }
            if ((scope == RotateScope.ENDPOINT || scope == RotateScope.ALL) && old.hasEndpoint()) {
                b.clearEndpoint();
                any = true;
            }
            if (!any) {
                throw new CredentialException(CredentialException.Code.NOTHING_TO_REVOKE,
                        "there is nothing active to revoke for that scope");
            }
            commit(old, b.build(now), "revoke:" + scope.name().toLowerCase(), actor);
        }
    }

    private void commit(CredentialSet old, CredentialSet next, String reason, String actor)
            throws CredentialException {
        try {
            store.save(next);
        } catch (IOException e) {
            throw new CredentialException(CredentialException.Code.PERSIST_FAILED,
                    "could not save the new credentials; the previous ones are still active", e);
        }
        current = next;
        reveal = null;
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("reason", reason);
        fields.put("actor", actor);
        fields.put("generationFrom", old.generation());
        fields.put("generationTo", next.generation());
        audit.record("credentials.changed", fields);
        for (Listener l : listeners) {
            try {
                l.credentialsChanged(old, next, reason);
            } catch (RuntimeException e) {
                log.error("A credential-change listener failed (sessions are still rejected by generation).", e);
            }
        }
    }

    // ------------------------------------------------------------------ one-time reveal

    /** Keeps freshly issued secrets in memory for the reveal window (used when the actor was the console). */
    public void stash(IssuedCredentials issued) {
        reveal = new Reveal(issued.token(), issued.endpointId(), issued.generation(),
                clock.instant().plus(revealWindow));
    }

    public boolean hasReveal() {
        Reveal r = reveal;
        return r != null && r.generation() == current.generation() && clock.instant().isBefore(r.expiresAt());
    }

    /** Returns the stashed secrets once; afterwards they exist nowhere in plaintext. */
    public Optional<Reveal> takeReveal() {
        synchronized (lock) {
            Reveal r = reveal;
            reveal = null;
            if (r == null || r.generation() != current.generation() || !clock.instant().isBefore(r.expiresAt())) {
                return Optional.empty();
            }
            return Optional.of(r);
        }
    }

    public void expireReveal() {
        Reveal r = reveal;
        if (r != null && !clock.instant().isBefore(r.expiresAt())) {
            synchronized (lock) {
                if (reveal == r) {
                    reveal = null;
                }
            }
        }
    }

    public void clearReveal() {
        reveal = null;
    }

    // ------------------------------------------------------------------ authentication

    /**
     * @param authMode        what the configuration demands
     * @param endpointSegment the secret path segment of the request ({@code /mcp/<segment>}), or {@code null}
     * @param bearerToken     the token from {@code Authorization: Bearer}, or {@code null}
     */
    public AuthDecision authenticate(AuthMode authMode, String endpointSegment, String bearerToken) {
        CredentialSet c = current;
        long gen = c.generation();
        if (authMode.needsSecretEndpoint() && c.endpointMode() != EndpointMode.DYNAMIC) {
            return new AuthDecision(AuthDecision.Result.UNAVAILABLE, gen, false);
        }
        if (!c.hasEndpoint()) {
            return new AuthDecision(AuthDecision.Result.NOT_FOUND, gen, false);
        }
        if (c.endpointMode() == EndpointMode.DYNAMIC) {
            if (endpointSegment == null) {
                return new AuthDecision(AuthDecision.Result.NOT_FOUND, gen, false);
            }
            if (!c.endpointMatches(endpointSegment)) {
                return new AuthDecision(AuthDecision.Result.NOT_FOUND, gen, true);
            }
        } else if (endpointSegment != null) {
            return new AuthDecision(AuthDecision.Result.NOT_FOUND, gen, false);
        }
        if (authMode.needsToken()) {
            if (bearerToken == null) {
                return new AuthDecision(AuthDecision.Result.UNAUTHORIZED, gen, false);
            }
            if (!c.tokenMatches(bearerToken)) {
                return new AuthDecision(AuthDecision.Result.UNAUTHORIZED, gen, true);
            }
        }
        return new AuthDecision(AuthDecision.Result.OK, gen, false);
    }
}
