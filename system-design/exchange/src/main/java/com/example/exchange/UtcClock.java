package com.example.exchange;

import java.time.Instant;

/** Read by the sequencer only. The engine takes its time from the input record, never from a clock. */
@FunctionalInterface
public interface UtcClock {
    long utcNanos();

    static UtcClock system() {
        return () -> {
            Instant now = Instant.now();
            return now.getEpochSecond() * 1_000_000_000L + now.getNano();
        };
    }
}
