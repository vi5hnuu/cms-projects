package com.example.ratelimiter.rules;

/** The algorithm and numbers of one rule. Each kind maps to one branch of check_all.lua. */
public sealed interface Limit {

    /** The quota and window advertised in RateLimit-Policy ({@code q} and {@code w}, seconds). */
    long quota();

    long windowSeconds();

    /** Human-readable form for the 429 body. */
    String describe();

    /**
     * Token bucket stored as GCRA (article 268): one request every {@code intervalMs}, bursts up to
     * {@code burst}. RateLimit-Policy can't express a bucket exactly, so it advertises the burst as the
     * quota and the time to refill it as the window (article 270).
     */
    record TokenBucket(long intervalMs, int burst) implements Limit {
        public long quota() { return burst; }
        public long windowSeconds() { return Math.max(1, Math.ceilDiv(burst * intervalMs, 1000)); }
        public String describe() {
            return "%s requests per second, bursts up to %d".formatted(perSecond(), burst);
        }
        private String perSecond() {
            double r = 1000.0 / intervalMs;
            return r == Math.rint(r) ? String.valueOf((long) r) : String.valueOf(r);
        }
    }

    /** Sliding window counter (article 269): previous window weighted by its overlap, plus the current one. */
    record SlidingWindow(int limit, long windowS) implements Limit {
        public long quota() { return limit; }
        public long windowSeconds() { return windowS; }
        public String describe() { return "%d requests per %d s".formatted(limit, windowS); }
    }

    /** Fixed window counter (article 269): the window is in the key name, e.g. one key per day. */
    record FixedWindow(int limit, long windowS) implements Limit {
        public long quota() { return limit; }
        public long windowSeconds() { return windowS; }
        public String describe() { return "%d requests per %d s".formatted(limit, windowS); }
    }
}
