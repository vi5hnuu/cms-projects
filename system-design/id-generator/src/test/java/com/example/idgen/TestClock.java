package com.example.idgen;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;

/**
 * A clock the tests move by hand. Frozen by default; tickEvery(n) makes it advance 1 ms every n reads,
 * so the generator's short waits finish deterministically instead of spinning forever.
 */
public class TestClock extends Clock {
    private long millis;
    private int readsPerMs;   // 0 = frozen
    private long reads;

    public TestClock(long epochMillis) {
        this.millis = epochMillis;
    }

    public synchronized void set(long epochMillis) { millis = epochMillis; }
    public synchronized void advance(long ms) { millis += ms; }
    public synchronized void tickEvery(int reads) { readsPerMs = reads; this.reads = 0; }
    public synchronized long reads() { return reads; }

    @Override
    public synchronized long millis() {
        long now = millis;
        reads++;
        if (readsPerMs > 0 && reads % readsPerMs == 0) millis++;
        return now;
    }

    @Override public Instant instant() { return Instant.ofEpochMilli(millis()); }
    @Override public ZoneId getZone() { return ZoneOffset.UTC; }
    @Override public Clock withZone(ZoneId zone) { return this; }
}
