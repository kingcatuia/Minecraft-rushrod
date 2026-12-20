package vn.uiacat.umcp.paper;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.concurrent.atomic.AtomicLong;
import org.junit.Test;

public class ThrottleTest {
    @Test
    public void oneThroughPerGap() {
        AtomicLong now = new AtomicLong(5);
        Throttle t = new Throttle(1000, now::get);
        assertTrue("the first one always passes, whatever the clock reads", t.tryAcquire());
        assertFalse(t.tryAcquire());
        now.set(999 + 5);
        assertFalse("still inside the gap", t.tryAcquire());
        now.set(1000 + 5);
        assertTrue("the gap is over", t.tryAcquire());
        assertFalse(t.tryAcquire());
    }

    @Test
    public void aClockThatStartsNegativeStillLetsTheFirstThrough() {
        AtomicLong now = new AtomicLong(Long.MIN_VALUE / 2); // System.nanoTime() may be negative
        Throttle t = new Throttle(1000, now::get);
        assertTrue(t.tryAcquire());
        assertFalse(t.tryAcquire());
        now.addAndGet(1000);
        assertTrue(t.tryAcquire());
    }
}
