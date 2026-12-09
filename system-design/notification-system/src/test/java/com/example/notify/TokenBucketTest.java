package com.example.notify;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

class TokenBucketTest {
    private static final long MS = TimeUnit.MILLISECONDS.toNanos(1);

    @Test
    void callersGetConsecutiveSlotsAtTheConfiguredRate() {
        AtomicLong now = new AtomicLong(1_000 * MS);
        TokenBucket bucket = new TokenBucket(10, now::get);       // 10 a second: one slot every 100 ms
        assertThat(bucket.reserve()).isZero();
        assertThat(bucket.reserve()).isEqualTo(100 * MS);
        assertThat(bucket.reserve()).isEqualTo(200 * MS);
        now.addAndGet(1_000 * MS);                                // an idle second is not saved up as a burst
        assertThat(bucket.reserve()).isZero();
        assertThat(bucket.reserve()).isEqualTo(100 * MS);
    }
}
