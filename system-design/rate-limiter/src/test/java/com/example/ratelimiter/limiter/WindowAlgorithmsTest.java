package com.example.ratelimiter.limiter;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.ratelimiter.limiter.LocalLimit.FixedWindowCounter;
import com.example.ratelimiter.limiter.LocalLimit.SlidingWindowCounter;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;

/** Article 269's window counters against the exact sliding log, with exact (simulated) times. */
class WindowAlgorithmsTest {

    static final int N = 60;                 // 60 requests
    static final long W = 60_000;            // per 60 s

    private static boolean tryAcquire(LocalLimit l, long now) {
        if (l.waitMs(now) > 0) return false;
        l.charge(now);
        return true;
    }

    /** Most requests allowed in any span of W, from a sorted list of allowed times. */
    private static int busiestWindow(List<Long> allowed) {
        int best = 0;
        for (int i = 0, j = 0; i < allowed.size(); i++) {
            while (allowed.get(i) - allowed.get(j) >= W) j++;
            best = Math.max(best, i - j + 1);
        }
        return best;
    }

    @Test
    void fixedWindowAdmitsTwiceTheLimitAcrossABoundaryButTheCounterDoesNot() {
        // 60 requests in the last second before :00 and 60 more in the first second after it.
        LocalLimit fixed = new FixedWindowCounter(N, W), counter = new SlidingWindowCounter(N, W);
        SlidingWindowLog log = new SlidingWindowLog(N, W);
        int f = 0, c = 0, l = 0;
        for (int i = 0; i < 120; i++) {
            long t = W - 1_000 + i * 2_000L / 120;        // 59.000 s ... 60.983 s
            if (tryAcquire(fixed, t)) f++;
            if (tryAcquire(counter, t)) c++;
            if (log.tryAcquire(t)) l++;
        }
        assertThat(f).isEqualTo(120);                     // the edge problem: 2N within 2 seconds
        assertThat(l).isEqualTo(60);
        assertThat(c).isEqualTo(60);                      // the previous window still weighs ~98%
    }

    @Test
    void slidingCounterStaysCloseToTheExactLogOnBurstyTraffic() {
        Random rnd = new Random(269);
        long fixedTotal = 0, counterTotal = 0, logTotal = 0;
        int worstFixed = 0, worstCounter = 0, worstLog = 0;
        for (int client = 0; client < 200; client++) {
            LocalLimit fixed = new FixedWindowCounter(N, W), counter = new SlidingWindowCounter(N, W);
            SlidingWindowLog log = new SlidingWindowLog(N, W);
            List<Long> f = new ArrayList<>(), c = new ArrayList<>(), l = new ArrayList<>();
            long t = rnd.nextInt(60_000);
            while (t < 30 * 60_000) {                     // 30 minutes of busy and quiet spells
                long spell = 5_000 + rnd.nextInt(115_000);
                double perSecond = rnd.nextBoolean() ? (0.5 + 2.5 * rnd.nextDouble()) * N / 60 : 0;
                for (long end = t + spell; t < end; ) {
                    if (perSecond > 0) {
                        if (tryAcquire(fixed, t)) f.add(t);
                        if (tryAcquire(counter, t)) c.add(t);
                        if (log.tryAcquire(t)) l.add(t);
                        t += Math.max(1, (long) (-Math.log(1 - rnd.nextDouble()) * 1000 / perSecond));
                    } else {
                        t = end;
                    }
                }
            }
            fixedTotal += f.size(); counterTotal += c.size(); logTotal += l.size();
            worstFixed = Math.max(worstFixed, busiestWindow(f));
            worstCounter = Math.max(worstCounter, busiestWindow(c));
            worstLog = Math.max(worstLog, busiestWindow(l));
        }
        double counterError = (double) counterTotal / logTotal - 1, fixedError = (double) fixedTotal / logTotal - 1;
        System.out.printf("allowed vs exact log: fixed %+.1f%% (busiest 60 s: %d), counter %+.1f%% (%d), log %d (%d)%n",
                100 * fixedError, worstFixed, 100 * counterError, worstCounter, logTotal, worstLog);

        assertThat(worstLog).isEqualTo(N);                // the log is exact in every span
        assertThat(Math.abs(counterError)).isLessThan(0.05);           // "within a few percent"
        assertThat(fixedError).isGreaterThan(counterError);
        assertThat(worstFixed).isGreaterThan(worstCounter);
        assertThat(worstFixed).isLessThanOrEqualTo(2 * N);
    }

    @Test
    void slidingCounterWaitIsExact() {
        // Previous window full (60), current empty: the estimate falls by 1 per second.
        SlidingWindowCounter counter = new SlidingWindowCounter(N, W);
        for (int i = 0; i < N; i++) counter.charge(0);
        long now = W + 15_000;                            // 15 s into the next window: estimate 45
        for (int i = 0; i < 15; i++) counter.charge(now); // 45 + 15 = 60, full
        long wait = counter.waitMs(now);
        assertThat(wait).isPositive();
        assertThat(counter.waitMs(now + wait - 1)).isPositive();
        assertThat(counter.waitMs(now + wait)).isZero();
    }
}
