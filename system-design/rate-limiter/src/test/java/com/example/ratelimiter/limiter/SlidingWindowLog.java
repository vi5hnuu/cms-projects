package com.example.ratelimiter.limiter;

import java.util.ArrayDeque;

/** The exact reference (article 269): remember every allowed request of the last window. Test-only. */
final class SlidingWindowLog {
    private final int limit;
    private final long w;
    private final ArrayDeque<Long> log = new ArrayDeque<>();

    SlidingWindowLog(int limit, long windowMs) {
        this.limit = limit;
        this.w = windowMs;
    }

    boolean tryAcquire(long now) {
        while (!log.isEmpty() && log.peekFirst() <= now - w) log.pollFirst();
        if (log.size() + 1 > limit) return false;
        log.addLast(now);
        return true;
    }
}
