package vn.uiacat.umcp.core.auth;

import java.time.Instant;

/**
 * Freshly generated secrets, handed to the administrator exactly once. This is the only place a plaintext token
 * exists in memory, and {@link #toString()} never reveals it.
 */
public final class IssuedCredentials {
    private final long generation;
    private final String token;
    private final String tokenHint;
    private final String endpointId;
    private final boolean tokenChanged;
    private final boolean endpointChanged;
    private final Instant issuedAt;

    public IssuedCredentials(long generation, String token, String tokenHint, String endpointId,
                             boolean endpointChanged, Instant issuedAt) {
        this.generation = generation;
        this.token = token;
        this.tokenHint = tokenHint;
        this.endpointId = endpointId;
        this.tokenChanged = token != null;
        this.endpointChanged = endpointChanged;
        this.issuedAt = issuedAt;
    }

    public long generation() {
        return generation;
    }

    /** The plaintext token, or {@code null} if this operation did not change the token. */
    public String token() {
        return token;
    }

    public String tokenHint() {
        return tokenHint;
    }

    /** The dynamic endpoint id after this operation, or {@code null} (fixed or revoked). */
    public String endpointId() {
        return endpointId;
    }

    public boolean tokenChanged() {
        return tokenChanged;
    }

    public boolean endpointChanged() {
        return endpointChanged;
    }

    public Instant issuedAt() {
        return issuedAt;
    }

    @Override
    public String toString() {
        return "IssuedCredentials[generation=" + generation
                + ", token=" + (tokenChanged ? "[hidden]" : "(unchanged)")
                + ", endpoint=" + (endpointChanged ? "[changed]" : "(unchanged)") + "]";
    }
}
