package com.example.ratelimiter.limiter;

import com.example.ratelimiter.rules.Limit;
import com.example.ratelimiter.rules.Limit.FixedWindow;
import com.example.ratelimiter.rules.Limit.SlidingWindow;
import com.example.ratelimiter.rules.Limit.TokenBucket;

/**
 * In-memory versions of the three algorithms in check_all.lua, with the same arithmetic. Times are
 * passed in (milliseconds), so tests drive them with exact clocks. Not thread-safe: callers lock.
 */
public sealed interface LocalLimit {

    /** Milliseconds until one more request would fit; 0 if it fits now. Changes nothing. */
    long waitMs(long now);

    /** Charge one request (only after {@code waitMs(now) == 0}); returns {available, windowMs}. */
    long[] charge(long now);

    static LocalLimit of(Limit limit) {
        return switch (limit) {
            case TokenBucket tb -> new Gcra(tb.intervalMs(), tb.burst());
            case SlidingWindow sw -> new SlidingWindowCounter(sw.limit(), sw.windowS() * 1000);
            case FixedWindow fw -> new FixedWindowCounter(fw.limit(), fw.windowS() * 1000);
        };
    }

    /** Token bucket stored as GCRA (article 268): one number, the theoretical arrival time. */
    final class Gcra implements LocalLimit {
        private final long interval;
        private final int burst;
        private long tat;

        public Gcra(long intervalMs, int burst) {
            this.interval = intervalMs;
            this.burst = burst;
        }

        public long waitMs(long now) {
            long next = Math.max(tat, now) + interval;
            return Math.max(0, next - burst * interval - now);
        }

        public long[] charge(long now) {
            tat = Math.max(tat, now) + interval;
            return new long[] {Math.floorDiv(now + burst * interval - tat, interval), tat - now};
        }
    }

    /** Sliding window counter (article 269): estimate = previous × (W − elapsed) / W + current. */
    final class SlidingWindowCounter implements LocalLimit {
        private final int limit;
        private final long w;
        private long n = Long.MIN_VALUE;
        private long cur, prev;

        public SlidingWindowCounter(int limit, long windowMs) {
            this.limit = limit;
            this.w = windowMs;
        }

        private void shift(long now) {
            long current = Math.floorDiv(now, w);
            if (current != n) {
                prev = current == n + 1 ? cur : 0;
                cur = 0;
                n = current;
            }
        }

        public double estimate(long now) {
            shift(now);
            return prev * (double) (w - Math.floorMod(now, w)) / w + cur;
        }

        public long waitMs(long now) {
            double est = estimate(now);
            if (est + 1 <= limit) return 0;
            long e = Math.floorMod(now, w);
            if (cur + 1 <= limit) return (long) Math.ceil(w - w * (double) (limit - 1 - cur) / prev) - e;
            return w - e + (long) Math.ceil(w - w * (double) (limit - 1) / cur);
        }

        public long[] charge(long now) {
            double est = estimate(now);
            cur++;
            return new long[] {(long) Math.floor(limit - est - 1), w - Math.floorMod(now, w)};
        }
    }

    /** Fixed window counter (article 269): resets at every multiple of the window. */
    final class FixedWindowCounter implements LocalLimit {
        private final int limit;
        private final long w;
        private long n = Long.MIN_VALUE;
        private long count;

        public FixedWindowCounter(int limit, long windowMs) {
            this.limit = limit;
            this.w = windowMs;
        }

        private void shift(long now) {
            if (Math.floorDiv(now, w) != n) {
                n = Math.floorDiv(now, w);
                count = 0;
            }
        }

        public long waitMs(long now) {
            shift(now);
            return count + 1 <= limit ? 0 : (n + 1) * w - now;
        }

        public long[] charge(long now) {
            shift(now);
            count++;
            return new long[] {limit - count, (n + 1) * w - now};
        }
    }
}
