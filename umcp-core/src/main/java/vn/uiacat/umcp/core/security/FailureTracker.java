package vn.uiacat.umcp.core.security;

import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;

/**
 * Per-key (client IP) brute-force protection: after {@code maxFailures} invalid credentials inside {@code windowMs}
 * the key is locked out for {@code lockoutMs}. Only credentials that were presented and were wrong should be
 * reported here; a request that simply carries no credentials is not a guess.
 */
public final class FailureTracker {
    private static final int MAX_KEYS = 50_000;

    private static final class Entry {
        int failures;
        long windowStartMs;
        long lockedUntilMs;
    }

    private final int maxFailures;
    private final long windowMs;
    private final long lockoutMs;
    private final LongSupplier millis;
    private final ConcurrentHashMap<String, Entry> entries = new ConcurrentHashMap<>();

    public FailureTracker(int maxFailures, long windowMs, long lockoutMs, LongSupplier millis) {
        this.maxFailures = maxFailures;
        this.windowMs = windowMs;
        this.lockoutMs = lockoutMs;
        this.millis = millis;
    }

    public FailureTracker(int maxFailures, long windowMs, long lockoutMs) {
        this(maxFailures, windowMs, lockoutMs, System::currentTimeMillis);
    }

    /** @return seconds the key is still locked out (rounded up), or 0 if it may proceed. */
    public long lockedForSeconds(String key) {
        if (maxFailures <= 0) {
            return 0;
        }
        Entry e = entries.get(key);
        if (e == null) {
            return 0;
        }
        synchronized (e) {
            long remaining = e.lockedUntilMs - millis.getAsLong();
            return remaining > 0 ? (remaining + 999) / 1000 : 0;
        }
    }

    /** @return true if this failure started a new lockout. */
    public boolean recordFailure(String key) {
        if (maxFailures <= 0) {
            return false;
        }
        long now = millis.getAsLong();
        if (entries.size() >= MAX_KEYS) {
            sweep();
            if (entries.size() >= MAX_KEYS) {
                entries.clear();
            }
        }
        Entry e = entries.computeIfAbsent(key, k -> new Entry());
        synchronized (e) {
            if (e.lockedUntilMs > now) {
                return false;
            }
            if (e.failures == 0 || now - e.windowStartMs > windowMs) {
                e.failures = 0;
                e.windowStartMs = now;
            }
            e.failures++;
            if (e.failures >= maxFailures) {
                e.lockedUntilMs = now + lockoutMs;
                e.failures = 0;
                return true;
            }
            return false;
        }
    }

    public void recordSuccess(String key) {
        Entry e = entries.get(key);
        if (e != null) {
            synchronized (e) {
                if (e.lockedUntilMs <= millis.getAsLong()) {
                    entries.remove(key, e);
                }
            }
        }
    }

    public void sweep() {
        long now = millis.getAsLong();
        entries.entrySet().removeIf(en -> {
            Entry e = en.getValue();
            synchronized (e) {
                return e.lockedUntilMs <= now && now - e.windowStartMs > windowMs;
            }
        });
    }

    public int lockedCount() {
        long now = millis.getAsLong();
        int n = 0;
        for (Entry e : entries.values()) {
            synchronized (e) {
                if (e.lockedUntilMs > now) {
                    n++;
                }
            }
        }
        return n;
    }
}
