package com.example.scheduler;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Random;
import org.junit.jupiter.api.Test;

class RetryPolicyTest {
    final RetryPolicy policy = new RetryPolicy(new Random(42));

    @Test
    void backoffIsTenSecondsTimesFourToTheNWithTwentyPercentJitterCappedAtAnHour() {
        long[] base = {10, 40, 160, 640, 2_560, 3_600, 3_600};
        for (int attempt = 1; attempt <= base.length; attempt++) {
            for (int i = 0; i < 1_000; i++) {
                long ms = policy.backoff(attempt).toMillis();
                assertThat(ms).isBetween(base[attempt - 1] * 800, base[attempt - 1] * 1_200);
            }
        }
    }

    @Test
    void onlyTransientAnswersAreRetried() {
        assertThat(RetryPolicy.retryable(503)).isTrue();
        assertThat(RetryPolicy.retryable(500)).isTrue();
        assertThat(RetryPolicy.retryable(408)).isTrue();
        assertThat(RetryPolicy.retryable(429)).isTrue();
        assertThat(RetryPolicy.retryable(400)).isFalse();
        assertThat(RetryPolicy.retryable(404)).isFalse();
        assertThat(RetryPolicy.retryable(410)).isFalse();
    }
}
