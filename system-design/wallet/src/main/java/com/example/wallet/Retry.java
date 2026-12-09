package com.example.wallet;

import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Supplier;

/**
 * Repeats an idempotent call until it gets an answer, with exponential backoff and full jitter,
 * up to a fixed number of tries. Empty means "still unknown", never "no".
 */
public final class Retry {
    private final int tries;
    private final Duration backoff;

    public Retry(int tries, Duration backoff) {
        this.tries = tries;
        this.backoff = backoff;
    }

    public <T> Optional<T> untilAnswered(Supplier<T> call) {
        for (int attempt = 0; attempt < tries; attempt++) {
            try {
                return Optional.of(call.get());
            } catch (NoAnswer e) {
                pause(attempt);
            }
        }
        return Optional.empty();
    }

    private void pause(int attempt) {
        long cap = backoff.toMillis() << attempt;
        if (cap <= 0) {
            return;
        }
        try {
            Thread.sleep(ThreadLocalRandom.current().nextLong(cap + 1));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
