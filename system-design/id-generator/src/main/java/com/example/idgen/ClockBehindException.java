package com.example.idgen;

/** The clock is more than MAX_BACKWARD_WAIT_MS behind the last millisecond used: drain, don't wait. */
public class ClockBehindException extends RuntimeException {
    private final long behindMs;

    public ClockBehindException(long behindMs) {
        super("clock is " + behindMs + " ms behind the last millisecond used");
        this.behindMs = behindMs;
    }

    public long behindMs() {
        return behindMs;
    }
}
