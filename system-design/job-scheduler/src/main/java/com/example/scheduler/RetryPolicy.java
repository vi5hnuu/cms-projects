package com.example.scheduler;

import java.time.Duration;
import java.util.Random;
import java.util.random.RandomGenerator;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * Article 360, deep dive 4: the wait before attempt n+1 is 10 s x 4^(n-1), capped at 1 hour, with +-20% jitter;
 * six attempts in all. Timeouts, refused connections, 5xx, 408 and 429 are retried; other 4xx are dead at once.
 */
@Component
public class RetryPolicy {
    public static final int MAX_ATTEMPTS = 6;
    static final Duration FIRST = Duration.ofSeconds(10);
    static final Duration CAP = Duration.ofHours(1);

    private final RandomGenerator random;

    @Autowired
    public RetryPolicy() {
        this(new Random());
    }

    RetryPolicy(RandomGenerator random) {            // tests pass a seeded generator
        this.random = random;
    }

    /** Wait after failed attempt {@code attempt} (1-based) before the next one. */
    public Duration backoff(int attempt) {
        double seconds = Math.min(FIRST.toSeconds() * Math.pow(4, attempt - 1), CAP.toSeconds());
        double jitter = 0.8 + 0.4 * random.nextDouble();      // 0.8 .. 1.2
        return Duration.ofMillis(Math.round(seconds * jitter * 1000));
    }

    public static boolean retryable(int httpStatus) {
        return httpStatus >= 500 || httpStatus == 408 || httpStatus == 429;
    }
}
