package vn.uiacat.umcp.core.auth;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import vn.uiacat.umcp.core.json.Json;

/**
 * Immutable snapshot of the server's credentials. The access token is never stored: only SHA-256(salt || token)
 * and a short non-reversible hint are kept. Every change produces a new snapshot with {@code generation + 1};
 * sessions are bound to a generation, so any change cuts every session authenticated under the old one.
 */
public final class CredentialSet {
    public static final int FORMAT_VERSION = 1;
    private static final byte[] DUMMY_SALT = new byte[Secrets.SALT_BYTES];
    private static final byte[] DUMMY_HASH = new byte[32];
    private static final int MAX_PRESENTED_LENGTH = 512;

    private final long generation;
    private final EndpointMode endpointMode;
    private final String endpointId;
    private final boolean endpointRevoked;
    private final byte[] tokenSalt;
    private final byte[] tokenHash;
    private final String tokenHint;
    private final Instant tokenCreatedAt;
    private final Instant endpointCreatedAt;
    private final Instant updatedAt;

    private CredentialSet(long generation, EndpointMode endpointMode, String endpointId, boolean endpointRevoked,
                          byte[] tokenSalt, byte[] tokenHash, String tokenHint, Instant tokenCreatedAt,
                          Instant endpointCreatedAt, Instant updatedAt) {
        this.generation = generation;
        this.endpointMode = endpointMode;
        this.endpointId = endpointId;
        this.endpointRevoked = endpointRevoked;
        this.tokenSalt = tokenSalt == null ? null : tokenSalt.clone();
        this.tokenHash = tokenHash == null ? null : tokenHash.clone();
        this.tokenHint = tokenHint;
        this.tokenCreatedAt = tokenCreatedAt;
        this.endpointCreatedAt = endpointCreatedAt;
        this.updatedAt = updatedAt;
    }

    /** No token and no endpoint: everything is rejected. Used for first run and as the fail-closed state. */
    public static CredentialSet empty(EndpointMode mode, Instant now) {
        return new CredentialSet(0, mode, null, mode == EndpointMode.FIXED, null, null, null, null, null, now);
    }

    public long generation() {
        return generation;
    }

    public EndpointMode endpointMode() {
        return endpointMode;
    }

    /** The secret path segment of a dynamic endpoint, or {@code null}. */
    public String endpointId() {
        return endpointId;
    }

    public String tokenHint() {
        return tokenHint;
    }

    public Instant tokenCreatedAt() {
        return tokenCreatedAt;
    }

    public Instant endpointCreatedAt() {
        return endpointCreatedAt;
    }

    public Instant updatedAt() {
        return updatedAt;
    }

    public boolean hasToken() {
        return tokenHash != null;
    }

    public boolean hasEndpoint() {
        return endpointMode == EndpointMode.FIXED ? !endpointRevoked : endpointId != null;
    }

    /** Constant-time token check; does the same amount of work whether or not a token exists. */
    public boolean tokenMatches(String presented) {
        byte[] salt = tokenSalt != null ? tokenSalt : DUMMY_SALT;
        byte[] expected = tokenHash != null ? tokenHash : DUMMY_HASH;
        boolean usable = presented != null && presented.length() <= MAX_PRESENTED_LENGTH;
        byte[] actual = Secrets.hash(salt, usable ? presented : "");
        boolean equal = Secrets.constantTimeEquals(actual, expected);
        return equal && tokenHash != null && usable;
    }

    /** Constant-time comparison of a presented dynamic endpoint id. */
    public boolean endpointMatches(String presented) {
        if (endpointId == null || presented == null) {
            return false;
        }
        return MessageDigest.isEqual(endpointId.getBytes(StandardCharsets.UTF_8),
                presented.getBytes(StandardCharsets.UTF_8));
    }

    public Builder toBuilder() {
        return new Builder(this);
    }

    // ------------------------------------------------------------------ persistence

    public Map<String, Object> toMap() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("version", (long) FORMAT_VERSION);
        m.put("generation", generation);
        m.put("endpointMode", endpointMode.id());
        m.put("endpointId", endpointId);
        m.put("endpointRevoked", endpointRevoked);
        m.put("tokenSalt", tokenSalt == null ? null : Secrets.b64(tokenSalt));
        m.put("tokenHash", tokenHash == null ? null : Secrets.b64(tokenHash));
        m.put("tokenHint", tokenHint);
        m.put("tokenCreatedAt", tokenCreatedAt == null ? null : tokenCreatedAt.toString());
        m.put("endpointCreatedAt", endpointCreatedAt == null ? null : endpointCreatedAt.toString());
        m.put("updatedAt", updatedAt == null ? null : updatedAt.toString());
        return m;
    }

    public static CredentialSet fromMap(Map<String, Object> m) {
        Long version = Json.asLong(m.get("version"));
        if (version == null || version != FORMAT_VERSION) {
            throw new IllegalArgumentException("unsupported credentials format version");
        }
        Long generation = Json.asLong(m.get("generation"));
        if (generation == null || generation < 0) {
            throw new IllegalArgumentException("invalid generation");
        }
        EndpointMode mode = EndpointMode.parse(Json.asString(m.get("endpointMode")), null);
        if (mode == null) {
            throw new IllegalArgumentException("invalid endpointMode");
        }
        String endpointId = Json.asString(m.get("endpointId"));
        Boolean revoked = Json.asBoolean(m.get("endpointRevoked"));
        String saltText = Json.asString(m.get("tokenSalt"));
        String hashText = Json.asString(m.get("tokenHash"));
        if ((saltText == null) != (hashText == null)) {
            throw new IllegalArgumentException("tokenSalt and tokenHash must both be present or both absent");
        }
        byte[] salt = null;
        byte[] hash = null;
        if (saltText != null) {
            try {
                salt = Secrets.unb64(saltText);
                hash = Secrets.unb64(hashText);
            } catch (IllegalArgumentException e) {
                throw new IllegalArgumentException("token fields are not valid base64");
            }
            if (salt.length < 8 || hash.length != 32) {
                throw new IllegalArgumentException("token fields have an unexpected size");
            }
        }
        if (mode == EndpointMode.FIXED && endpointId != null) {
            throw new IllegalArgumentException("a fixed endpoint must not carry an endpointId");
        }
        return new CredentialSet(generation, mode, endpointId, revoked != null && revoked, salt, hash,
                Json.asString(m.get("tokenHint")), instant(m.get("tokenCreatedAt")),
                instant(m.get("endpointCreatedAt")), instant(m.get("updatedAt")));
    }

    private static Instant instant(Object v) {
        String s = Json.asString(v);
        if (s == null) {
            return null;
        }
        try {
            return Instant.parse(s);
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("invalid timestamp");
        }
    }

    // ------------------------------------------------------------------ builder

    /** Collects the changes of one operation; {@link #build} bumps the generation exactly once. */
    public static final class Builder {
        private EndpointMode mode;
        private String endpointId;
        private boolean endpointRevoked;
        private byte[] tokenSalt;
        private byte[] tokenHash;
        private String tokenHint;
        private Instant tokenCreatedAt;
        private Instant endpointCreatedAt;
        private final long baseGeneration;

        private Builder(CredentialSet s) {
            this.mode = s.endpointMode;
            this.endpointId = s.endpointId;
            this.endpointRevoked = s.endpointRevoked;
            this.tokenSalt = s.tokenSalt;
            this.tokenHash = s.tokenHash;
            this.tokenHint = s.tokenHint;
            this.tokenCreatedAt = s.tokenCreatedAt;
            this.endpointCreatedAt = s.endpointCreatedAt;
            this.baseGeneration = s.generation;
        }

        public Builder mode(EndpointMode newMode) {
            this.mode = newMode;
            return this;
        }

        public Builder token(String plainToken, Instant now) {
            byte[] salt = Secrets.newSalt();
            this.tokenSalt = salt;
            this.tokenHash = Secrets.hash(salt, plainToken);
            this.tokenHint = hintOf(plainToken);
            this.tokenCreatedAt = now;
            return this;
        }

        public Builder clearToken() {
            this.tokenSalt = null;
            this.tokenHash = null;
            this.tokenHint = null;
            this.tokenCreatedAt = null;
            return this;
        }

        /** Dynamic mode: a fresh secret id. Fixed mode: (re)activates the constant endpoint. */
        public Builder activateEndpoint(String newIdOrNull, Instant now) {
            this.endpointId = mode == EndpointMode.DYNAMIC ? newIdOrNull : null;
            this.endpointRevoked = false;
            this.endpointCreatedAt = now;
            return this;
        }

        public Builder clearEndpoint() {
            this.endpointId = null;
            this.endpointRevoked = true;
            return this;
        }

        public CredentialSet build(Instant now) {
            return new CredentialSet(baseGeneration + 1, mode, endpointId, endpointRevoked, tokenSalt, tokenHash,
                    tokenHint, tokenCreatedAt, endpointCreatedAt, now);
        }
    }

    /** First characters after the prefix: enough for an admin to recognise a token, useless to an attacker. */
    public static String hintOf(String token) {
        int prefix = token.startsWith(Secrets.TOKEN_PREFIX) ? Secrets.TOKEN_PREFIX.length() : 0;
        int end = Math.min(token.length(), prefix + 4);
        return token.substring(0, end) + "…";
    }
}
