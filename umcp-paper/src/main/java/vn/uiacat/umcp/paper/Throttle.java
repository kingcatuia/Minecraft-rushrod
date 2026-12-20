package vn.uiacat.umcp.paper;

import java.util.function.LongSupplier;

/** Lets one thing through per time gap, so an attacker cannot turn security alerts into chat spam. */
final class Throttle {
    private final long gapNanos;
    private final LongSupplier nanoClock;
    private boolean used;
    private long last;

    Throttle(long gapNanos, LongSupplier nanoClock) {
        this.gapNanos = gapNanos;
        this.nanoClock = nanoClock;
    }

    /** True for the first call and then at most once per gap. */
    synchronized boolean tryAcquire() {
        long now = nanoClock.getAsLong();
        if (used && now - last < gapNanos) {
            return false;
        }
        used = true;
        last = now;
        return true;
    }
}
