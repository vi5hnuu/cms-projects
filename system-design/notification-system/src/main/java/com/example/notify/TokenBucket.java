package com.example.notify;

import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

/**
 * Paces sends to one provider: each caller reserves the next free slot and sleeps until it.
 * In-process here; production shares it across workers through Redis or an allocator (articles 268, 271).
 */
public class TokenBucket {
    private final long intervalNanos;
    private final LongSupplier nanoTime;
    private long nextFree;

    public TokenBucket(int perSecond, LongSupplier nanoTime) {
        this.intervalNanos = TimeUnit.SECONDS.toNanos(1) / perSecond;
        this.nanoTime = nanoTime;
        this.nextFree = nanoTime.getAsLong();
    }

    /** Nanoseconds the caller must wait for its slot. */
    synchronized long reserve() {
        long now = nanoTime.getAsLong();
        long slot = Math.max(nextFree, now);
        nextFree = slot + intervalNanos;
        return slot - now;
    }

    public void acquire() {
        long wait = reserve();
        if (wait <= 0) return;
        try {
            TimeUnit.NANOSECONDS.sleep(wait);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
