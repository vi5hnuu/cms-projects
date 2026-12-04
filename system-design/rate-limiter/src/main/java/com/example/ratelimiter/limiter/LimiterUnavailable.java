package com.example.ratelimiter.limiter;

/** The limiter couldn't decide: Redis timed out, is down, or the script failed. */
public class LimiterUnavailable extends RuntimeException {
    public LimiterUnavailable(Throwable cause) {
        super(cause.getMessage(), cause);
    }
}
