package vn.uiacat.umcp.core.auth;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;

/** Cryptographically secure generation and hashing of tokens, endpoint ids, session ids and salts. */
public final class Secrets {
    public static final String TOKEN_PREFIX = "umcp_";
    /** 32 random bytes = 256 bits of entropy. */
    public static final int TOKEN_BYTES = 32;
    /** 18 random bytes = 144 bits; rendered as 24 URL-safe characters. */
    public static final int ENDPOINT_BYTES = 18;
    public static final int SESSION_BYTES = 24;
    public static final int SALT_BYTES = 16;

    private static final SecureRandom RNG = new SecureRandom();
    private static final Base64.Encoder B64URL = Base64.getUrlEncoder().withoutPadding();
    private static final char[] CODE_ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789".toCharArray();

    private Secrets() {
    }

    public static String newToken() {
        return TOKEN_PREFIX + randomB64(TOKEN_BYTES);
    }

    public static String newEndpointId() {
        return randomB64(ENDPOINT_BYTES);
    }

    public static String newSessionId() {
        return randomB64(SESSION_BYTES);
    }

    public static byte[] newSalt() {
        byte[] salt = new byte[SALT_BYTES];
        RNG.nextBytes(salt);
        return salt;
    }

    /** Short, human-typeable code (no 0/O/1/I) for in-game confirmations. */
    public static String newShortCode(int length) {
        char[] out = new char[length];
        for (int i = 0; i < length; i++) {
            out[i] = CODE_ALPHABET[RNG.nextInt(CODE_ALPHABET.length)];
        }
        return new String(out);
    }

    public static String randomB64(int bytes) {
        byte[] raw = new byte[bytes];
        RNG.nextBytes(raw);
        return B64URL.encodeToString(raw);
    }

    /** SHA-256(salt || secret). Secrets are high entropy, so a fast hash is appropriate. */
    public static byte[] hash(byte[] salt, String secret) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            md.update(salt);
            md.update(secret.getBytes(StandardCharsets.UTF_8));
            return md.digest();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    public static String sha256Hex(String text) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] d = md.digest(text.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(d.length * 2);
            for (byte b : d) {
                sb.append(Character.forDigit((b >> 4) & 0xF, 16)).append(Character.forDigit(b & 0xF, 16));
            }
            return sb.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    /** Constant-time comparison. */
    public static boolean constantTimeEquals(byte[] a, byte[] b) {
        if (a == null || b == null) {
            return false;
        }
        return MessageDigest.isEqual(a, b);
    }

    public static String b64(byte[] data) {
        return Base64.getEncoder().encodeToString(data);
    }

    public static byte[] unb64(String text) {
        return Base64.getDecoder().decode(text);
    }
}
