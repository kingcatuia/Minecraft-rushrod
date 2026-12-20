package vn.uiacat.umcp.core.security;

import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;

/** Per-key token-bucket rate limiter (refills continuously). Thread-safe, memory bounded. */
public final class TokenBucketLimiter {
    private static final int MAX_KEYS = 50_000;

    private static final class Bucket {
        double tokens;
        long lastNanos;
        long touchedNanos;
    }

    private final double ratePerNano;
    private final double burst;
    private final LongSupplier nanoClock;
    private final ConcurrentHashMap<String, Bucket> buckets = new ConcurrentHashMap<>();

    /**
     * @param perMinute sustained requests per minute per key; {@code <= 0} disables limiting
     * @param burst     bucket capacity (max requests in a sudden burst)
     */
    public TokenBucketLimiter(int perMinute, int burst, LongSupplier nanoClock) {
        this.ratePerNano = perMinute <= 0 ? 0 : perMinute / 60.0 / 1_000_000_000.0;
        this.burst = Math.max(1, burst);
        this.nanoClock = nanoClock;
        this.disabled = perMinute <= 0;
    }

    private final boolean disabled;

    public TokenBucketLimiter(int perMinute, int burst) {
        this(perMinute, burst, System::nanoTime);
    }

    public boolean tryAcquire(String key) {
        if (disabled) {
            return true;
        }
        long now = nanoClock.getAsLong();
        if (buckets.size() >= MAX_KEYS) {
            sweep(60L * 1_000_000_000L);
            if (buckets.size() >= MAX_KEYS) {
                buckets.clear();
            }
        }
        Bucket b = buckets.computeIfAbsent(key, k -> {
            Bucket nb = new Bucket();
            nb.tokens = burst;
            nb.lastNanos = now;
            return nb;
        });
        synchronized (b) {
            double refill = (now - b.lastNanos) * ratePerNano;
            b.tokens = Math.min(burst, b.tokens + Math.max(0, refill));
            b.lastNanos = now;
            b.touchedNanos = now;
            if (b.tokens >= 1.0) {
                b.tokens -= 1.0;
                return true;
            }
            return false;
        }
    }

    /** Drops buckets that have been idle for {@code idleNanos}. */
    public void sweep(long idleNanos) {
        long now = nanoClock.getAsLong();
        buckets.entrySet().removeIf(e -> now - e.getValue().touchedNanos > idleNanos);
    }

    public int size() {
        return buckets.size();
    }
}
