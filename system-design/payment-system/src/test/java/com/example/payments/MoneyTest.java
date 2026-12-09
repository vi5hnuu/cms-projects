package com.example.payments;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** Article 344: percentages in integer minor units, rounded half up. */
class MoneyTest {
    @Test
    void percentagesRoundHalfUp() {
        assertThat(Money.pct(995, 1_000)).isEqualTo(100);        // 10% of 9.95 = 0.995 -> 1.00
        assertThat(Money.pct(1234, 1_000)).isEqualTo(123);       // 10% of JPY 1,234 -> 123
        assertThat(Money.commission(42000)).isEqualTo(4200);
    }

    @Test
    void theFeeEstimateMatchesTheArticles() {
        assertThat(Money.estimatedPspFee(48500)).isEqualTo(704); // 1.4% + 0.25 on 485.00 (344)
        assertThat(Money.estimatedPspFee(12900)).isEqualTo(206); // 345's fee-differs example
    }
}
