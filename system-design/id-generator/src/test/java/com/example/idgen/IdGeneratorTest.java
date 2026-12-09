package com.example.idgen;

import static com.example.idgen.IdLayout.EPOCH_MS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/** The generator's rules with an injected clock: backward steps, sequence rollover, lease deadline. */
@Timeout(10)
class IdGeneratorTest {
    static final long T = Instant.parse("2026-11-27T10:00:00.123Z").toEpochMilli();
    static final long t = T - EPOCH_MS;   // the same moment in ID milliseconds

    TestClock clock = new TestClock(T);
    IdGenerator generator = new IdGenerator(clock);

    static Lease lease(long notBeforeMs, long deadlineMs) {
        return new Lease(1, 5, 1, notBeforeMs, deadlineMs, System.nanoTime() + TimeUnit.HOURS.toNanos(1));
    }

    static long timeOf(long id) { return id >>> 22; }
    static long seqOf(long id) { return id & IdLayout.MAX_SEQ; }

    @BeforeEach
    void claim() {
        generator.start(lease(0, t + 60_000));
    }

    @Test
    void idCarriesTimeRegionNodeAndSequence() {
        long[] ids = generator.next(2);
        assertThat(IdLayout.decode(ids[0])).isEqualTo(
                new IdLayout.Decoded(Long.toString(ids[0]), "2026-11-27T10:00:00.123Z", 1, 5, 0));
        assertThat(seqOf(ids[1])).isEqualTo(1);
    }

    @Test
    void noLeaseNoIds() {
        assertThatThrownBy(() -> new IdGenerator(clock).next(1)).isInstanceOf(LeaseLostException.class);
    }

    @Test
    void smallBackwardStepIsWaitedOut() {
        long before = generator.next(3)[2];
        clock.set(T - 5);
        clock.tickEvery(1);                       // time moves on while the generator waits
        long after = generator.next(1)[0];
        assertThat(clock.reads()).isGreaterThanOrEqualTo(5);   // it waited ~5 ms, not 0
        assertThat(timeOf(after)).isEqualTo(t);   // never a time before the last one used
        assertThat(after).isGreaterThan(before);
    }

    @Test
    void largeBackwardStepIsRefusedUntilTheClockCatchesUp() {
        generator.next(1);
        clock.set(T - 2_000);
        assertThatThrownBy(() -> generator.next(1))
                .isInstanceOfSatisfying(ClockBehindException.class, e -> assertThat(e.behindMs()).isEqualTo(2_000));
        clock.set(T + 1);
        assertThat(timeOf(generator.next(1)[0])).isEqualTo(t + 1);
    }

    @Test
    void sequenceRollsOverToTheNextMillisecondAfter4096() {
        clock.tickEvery(5_000);                   // 4,096 reads stay in one millisecond
        long[] ids = generator.next(4_097);
        for (int i = 0; i < 4_096; i++) {
            assertThat(timeOf(ids[i])).isEqualTo(t);
            assertThat(seqOf(ids[i])).isEqualTo(i);
        }
        assertThat(timeOf(ids[4_096])).isEqualTo(t + 1);
        assertThat(seqOf(ids[4_096])).isZero();
    }

    @Test
    void neverMintsATimePastTheLeaseDeadline() {
        generator.start(lease(0, t + 10));
        clock.set(T + 10);
        generator.next(1);                        // exactly the deadline: allowed
        clock.set(T + 11);
        assertThatThrownBy(() -> generator.next(1)).isInstanceOf(LeaseLostException.class);
    }

    @Test
    void aRefusalLeavesNoStateBehind() {
        // If a refused call had already reset the sequence, the IDs below would repeat (t, 1).
        generator.start(lease(0, t));
        long[] first = generator.next(3);         // (t,0) (t,1) (t,2)
        clock.set(T + 1);
        assertThatThrownBy(() -> generator.next(1)).isInstanceOf(LeaseLostException.class);
        generator.extend(t + 60_000, System.nanoTime() + TimeUnit.HOURS.toNanos(1));
        clock.set(T);                             // a 1 ms step back after the renewal
        long next = generator.next(1)[0];
        assertThat(first).doesNotContain(next);
        assertThat(next).isGreaterThan(first[2]);
    }

    @Test
    void aNewHolderWaitsForNotBefore() {
        generator.start(lease(t + 5, t + 60_000));   // the previous holder's deadline was t + 4
        clock.tickEvery(1);
        assertThat(timeOf(generator.next(1)[0])).isEqualTo(t + 5);

        generator.start(lease(t + 30_000, t + 60_000));
        assertThatThrownBy(() -> generator.next(1)).isInstanceOf(ClockBehindException.class);  // drain
    }

    @Test
    void eightThreadsGetDistinctIncreasingIds() throws Exception {
        IdGenerator real = new IdGenerator(Clock.systemUTC());
        real.start(lease(0, Long.MAX_VALUE));
        ExecutorService pool = Executors.newFixedThreadPool(8);
        List<Future<long[]>> results = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            results.add(pool.submit(() -> {
                long[] mine = new long[100_000];
                for (int j = 0; j < mine.length; j += 100) System.arraycopy(real.next(100), 0, mine, j, 100);
                return mine;
            }));
        }
        Set<Long> all = new HashSet<>();
        for (Future<long[]> f : results) {
            long[] mine = f.get();
            long[] sorted = mine.clone();
            Arrays.sort(sorted);
            assertThat(mine).isEqualTo(sorted);   // each caller sees increasing IDs
            for (long id : mine) all.add(id);
        }
        pool.shutdown();
        assertThat(all).hasSize(800_000);
    }
}
