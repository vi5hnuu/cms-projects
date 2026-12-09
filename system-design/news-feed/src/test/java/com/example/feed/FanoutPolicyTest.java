package com.example.feed;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

/** Push or pull per source, with article 296's thresholds: pull above 100,000, back to push below 80,000. */
class FanoutPolicyTest {
    final FanoutPolicy policy = new FanoutPolicy(100_000, 80_000);

    static Source page(long followers, boolean pulledNow) {
        return new Source("p-1", true, followers, pulledNow);
    }

    @Test
    void peopleAreAlwaysPushed() {
        assertThat(policy.pulled(new Source("u-1", false, 5_000_000, false))).isFalse();
    }

    @Test
    void pagesSwitchToPullAboveTheThreshold() {
        assertThat(policy.pulled(page(100_000, false))).isFalse();
        assertThat(policy.pulled(page(100_001, false))).isTrue();
    }

    @Test
    void hysteresisKeepsAPageNearTheLineFromFlipping() {
        assertThat(policy.pulled(page(90_000, true))).isTrue();      // pulled page shrinking: still pulled
        assertThat(policy.pulled(page(80_000, true))).isTrue();
        assertThat(policy.pulled(page(79_999, true))).isFalse();     // back to push only below 80,000
        assertThat(policy.pulled(page(90_000, false))).isFalse();    // pushed page growing: still pushed
    }

    @Test
    void thresholdsMustLeaveAGap() {
        assertThatThrownBy(() -> new FanoutPolicy(80_000, 100_000)).isInstanceOf(IllegalArgumentException.class);
    }
}
