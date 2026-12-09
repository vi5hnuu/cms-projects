package com.example.idgen;

import static com.example.idgen.IdLayout.EPOCH_MS;
import static com.example.idgen.IdLayout.MAX_SEQ;

import java.time.Clock;
import org.springframework.stereotype.Component;

/**
 * The generator: time | worker | sequence, under two rules. It never puts a time later than the
 * lease's confirmed deadline into an ID, and it never goes back: a small backward clock step is
 * waited out, a larger one is refused (the node drains until its clock passes the last ms used).
 */
@Component
public class IdGenerator {
    static final long MAX_BACKWARD_WAIT_MS = 10;

    private final Clock clock;
    private Lease lease = Lease.NONE;
    private long lastMs;   // last millisecond (since the epoch) put in an ID
    private long seq;      // last sequence number used in lastMs

    public IdGenerator(Clock clock) {
        this.clock = clock;
    }

    /** A fresh claim: behave as if millisecond notBefore - 1 were already full. */
    public synchronized void start(Lease claimed) {
        lease = claimed;
        lastMs = claimed.notBeforeMs() - 1;
        seq = MAX_SEQ;
    }

    /** A renewal the store confirmed: same number and generation, later deadline. */
    public synchronized void extend(long wallDeadlineMs, long monoDeadlineNanos) {
        lease = lease.renewed(wallDeadlineMs, monoDeadlineNanos);
    }

    /** Lease lost or clock no longer trusted: refuse everything until the next claim. */
    public synchronized void stop() {
        lease = Lease.NONE;
    }

    public synchronized Lease lease() {
        return lease;
    }

    public synchronized long lastMs() {
        return lastMs;
    }

    public synchronized long[] next(int count) {
        long[] ids = new long[count];
        for (int i = 0; i < count; i++) {
            long now = clock.millis() - EPOCH_MS;
            if (now < lastMs) {                                    // the clock stepped back
                if (lastMs - now > MAX_BACKWARD_WAIT_MS) throw new ClockBehindException(lastMs - now);
                now = waitUntil(lastMs);                           // a small step: wait it out
            }
            long s = (now == lastMs) ? seq + 1 : 0;
            if (s > MAX_SEQ) { now = waitUntil(lastMs + 1); s = 0; }      // 4,096 used: next ms
            if (now > lease.deadlineMs()) throw new LeaseLostException();  // never outside the lease
            lastMs = now;                                          // commit only after every check,
            seq = s;                                               // so a refusal changes nothing
            ids[i] = (now << 22) | ((long) lease.worker() << 12) | seq;
        }
        return ids;
    }

    /** Spins (at most about MAX_BACKWARD_WAIT_MS) until the clock reaches ms. */
    private long waitUntil(long ms) {
        long now;
        while ((now = clock.millis() - EPOCH_MS) < ms) Thread.onSpinWait();
        return now;
    }
}
