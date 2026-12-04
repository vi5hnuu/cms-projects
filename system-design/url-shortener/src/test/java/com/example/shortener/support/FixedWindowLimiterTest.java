package com.example.shortener.support;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.shortener.TestClock;
import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.Test;

class FixedWindowLimiterTest {
    @Test
    void allowsTheLimitPerMinuteThenResets() {
        TestClock clock = new TestClock(Instant.parse("2026-11-26T09:00:10Z"));
        FixedWindowLimiter limiter = new FixedWindowLimiter(clock);
        for (int i = 0; i < 30; i++) assertThat(limiter.tryAcquire("203.0.113.9", 30)).isTrue();
        assertThat(limiter.tryAcquire("203.0.113.9", 30)).isFalse();
        assertThat(limiter.exhausted("203.0.113.9", 30)).isTrue();
        assertThat(limiter.tryAcquire("198.51.100.7", 30)).isTrue();   // other clients are unaffected
        assertThat(limiter.secondsToReset()).isEqualTo(50);

        clock.advance(Duration.ofSeconds(50));                        // next minute
        assertThat(limiter.exhausted("203.0.113.9", 30)).isFalse();
        assertThat(limiter.tryAcquire("203.0.113.9", 30)).isTrue();
    }
}
