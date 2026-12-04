package com.example.shortener.support;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import java.time.Clock;
import java.time.Duration;

/**
 * Counts events per key in one-minute windows (article 268). In-memory and per server: the course's
 * rate-limiter project shows the shared, Redis-backed version (article 271). Here a per-server
 * limit is enough, and it keeps working when Redis is down.
 */
public class FixedWindowLimiter {
    private static final long WINDOW_MS = 60_000;

    private record Window(long start, int count) {}

    private final Clock clock;
    private final Cache<String, Window> windows =
            Caffeine.newBuilder().expireAfterAccess(Duration.ofMinutes(2)).maximumSize(1_000_000).build();

    public FixedWindowLimiter(Clock clock) {
        this.clock = clock;
    }

    /** Counts one event; false if the key had already used its limit in this window. */
    public boolean tryAcquire(String key, int limit) {
        long start = windowStart();
        boolean[] allowed = new boolean[1];
        windows.asMap().compute(key, (k, w) -> {
            if (w == null || w.start() != start) w = new Window(start, 0);
            allowed[0] = w.count() < limit;
            return allowed[0] ? new Window(start, w.count() + 1) : w;
        });
        return allowed[0];
    }

    /** True if the key has no events left in this window (does not count anything). */
    public boolean exhausted(String key, int limit) {
        Window w = windows.getIfPresent(key);
        return w != null && w.start() == windowStart() && w.count() >= limit;
    }

    /** Seconds until the current window ends: the Retry-After value. */
    public long secondsToReset() {
        long now = clock.millis();
        return Math.max(1, (windowStart() + WINDOW_MS - now + 999) / 1000);
    }

    private long windowStart() {
        long now = clock.millis();
        return now - Math.floorMod(now, WINDOW_MS);
    }
}
