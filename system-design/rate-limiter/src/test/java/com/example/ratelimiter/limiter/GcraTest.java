package com.example.ratelimiter.limiter;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.ratelimiter.limiter.LocalLimit.Gcra;
import org.junit.jupiter.api.Test;

/** The token bucket as GCRA with exact times (article 268's numbers: 5 per second, burst 20). */
class GcraTest {

    private final Gcra bucket = new Gcra(200, 20);       // T = 200 ms

    private boolean tryAcquire(long now) {
        if (bucket.waitMs(now) > 0) return false;
        bucket.charge(now);
        return true;
    }

    @Test
    void allowsExactlyTheBurstThenOnePerInterval() {
        int burst = 0;
        while (tryAcquire(0)) burst++;
        assertThat(burst).isEqualTo(20);
        assertThat(bucket.waitMs(0)).isEqualTo(200);      // the next token arrives one interval later

        // From then on, exactly one request per 200 ms, however hard the client pushes.
        for (long t = 1; t <= 10_000; t++) {
            boolean ok = tryAcquire(t);
            assertThat(ok).as("t=%d", t).isEqualTo(t % 200 == 0);
        }
    }

    @Test
    void aScraperAt20PerSecondGets69InTheFirstTenSeconds() {
        int allowed = 0;
        for (long t = 0; t < 10_000; t += 50) {          // 200 requests, one every 50 ms
            if (tryAcquire(t)) allowed++;
        }
        assertThat(allowed).isEqualTo(69);                // 20 + 5 per second, bound 70
    }

    @Test
    void waitWithFourTenthsOfATokenIs120Ms() {
        // 0.4 tokens left: the stored arrival time is 19.6 intervals ahead (article 270, practice 3).
        Gcra b = new Gcra(200, 20);
        for (int i = 0; i < 20; i++) b.charge(0);         // empty at t=0, tat = 4000
        long now = 80;                                    // 80 ms later 0.4 tokens are back
        assertThat(b.waitMs(now)).isEqualTo(120);         // (1 - 0.4) / 5 per s = 0.12 s
    }

    @Test
    void chargeReportsWholeTokensLeftAndTimeToFull() {
        long[] left = bucket.charge(0);
        assertThat(left).containsExactly(19, 200);
    }
}
