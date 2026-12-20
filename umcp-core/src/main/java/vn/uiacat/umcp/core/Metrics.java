package vn.uiacat.umcp.core;

import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.LongAdder;

/** Cheap counters for {@code /umcp status}. No request content is ever recorded here. */
public final class Metrics {
    public final LongAdder requests = new LongAdder();
    public final LongAdder authFailures = new LongAdder();
    public final LongAdder rateLimited = new LongAdder();
    public final LongAdder lockouts = new LongAdder();
    public final LongAdder rejectedOrigins = new LongAdder();
    public final LongAdder toolCalls = new LongAdder();
    public final LongAdder toolErrors = new LongAdder();
    public final LongAdder sessionsCreated = new LongAdder();
    public final LongAdder sessionsCut = new LongAdder();
    public final AtomicLong lastRequestMillis = new AtomicLong();
    public final AtomicLong lastAuthFailureMillis = new AtomicLong();
    public final AtomicLong startedMillis = new AtomicLong();
}
