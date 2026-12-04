package com.example.kvstore.cluster;

import java.util.ArrayDeque;
import java.util.Deque;

/**
 * Phi accrual failure detector for one remote node. Instead of a yes/no timeout it gives a suspicion level:
 * phi = -log10(probability that a heartbeat would still be this late). With inter-arrival times modelled as
 * exponential (as Cassandra does), that is elapsed / (mean interval * ln 10); phi 8 means "a gap this long
 * happens about once in 10^8 heartbeats".
 */
public final class PhiAccrualDetector {

    private final int window;
    private final long maxInterval;
    private final Deque<Long> intervals = new ArrayDeque<>();
    private long sum;
    private long lastArrival;

    public PhiAccrualDetector(long expectedIntervalMillis, int window, long nowMillis) {
        this.window = window;
        // Gaps far above normal (the node was down, or restarted) would inflate the mean and slow the next
        // detection, so like Cassandra's max interval they are not recorded.
        this.maxInterval = 4 * expectedIntervalMillis;
        this.lastArrival = nowMillis;
        add(expectedIntervalMillis);   // bootstrap the mean before any heartbeat has arrived
    }

    public synchronized void heartbeat(long nowMillis) {
        long interval = nowMillis - lastArrival;
        if (interval > 0 && interval <= maxInterval) {
            add(interval);
        }
        lastArrival = nowMillis;
    }

    public synchronized double phi(long nowMillis) {
        double mean = (double) sum / intervals.size();
        return Math.max(0, nowMillis - lastArrival) / (mean * Math.log(10));
    }

    private void add(long interval) {
        intervals.addLast(interval);
        sum += interval;
        if (intervals.size() > window) {
            sum -= intervals.removeFirst();
        }
    }
}
