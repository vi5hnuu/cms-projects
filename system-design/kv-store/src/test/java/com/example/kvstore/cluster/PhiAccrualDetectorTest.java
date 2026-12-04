package com.example.kvstore.cluster;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

class PhiAccrualDetectorTest {

    @Test
    void phiGrowsWithSilenceInUnitsOfTheMeanInterval() {
        PhiAccrualDetector d = new PhiAccrualDetector(1000, 100, 0);
        for (long t = 1000; t <= 20_000; t += 1000) {
            d.heartbeat(t);
        }
        // Mean interval 1 s: phi = elapsed / (1 s * ln 10).
        assertThat(d.phi(20_000)).isZero();
        assertThat(d.phi(21_000)).isCloseTo(1 / Math.log(10), within(1e-9));
        assertThat(d.phi(20_000 + 18_000)).isLessThan(8);
        assertThat(d.phi(20_000 + 19_000)).isGreaterThan(8);   // about 18.4 s of silence crosses phi = 8
    }

    @Test
    void aNodeThatUsuallyBeatsSlowlyIsGivenMoreTime() {
        PhiAccrualDetector fast = new PhiAccrualDetector(1000, 100, 0);
        PhiAccrualDetector slow = new PhiAccrualDetector(3000, 100, 0);
        for (long t = 1; t <= 20; t++) {
            fast.heartbeat(t * 1000);
            slow.heartbeat(t * 3000);
        }
        assertThat(fast.phi(20_000 + 10_000)).isGreaterThan(slow.phi(60_000 + 10_000));
    }

    @Test
    void aLongGapSuchAsARestartDoesNotInflateTheMean() {
        PhiAccrualDetector d = new PhiAccrualDetector(1000, 100, 0);
        for (long t = 1000; t <= 10_000; t += 1000) {
            d.heartbeat(t);
        }
        d.heartbeat(300_000);   // back after five minutes
        assertThat(d.phi(301_000)).isCloseTo(1 / Math.log(10), within(1e-9));
    }
}
