package com.example.mq;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Article 324, deep dive 1, on the leader: the high watermark, acks=all, the ISR and min.insync.replicas.
 * Followers 2 and 3 are played by calling onFollowerFetch with the offset they would fetch from;
 * an injected clock stands in for the 30 s of replica.lag.time.max.ms.
 */
class PartitionTest {
    static final long LAG_MS = 30_000;

    @TempDir Path dir;
    final TestClock clock = new TestClock(1_000_000);
    PartitionLog log;

    Partition leader(long produceTimeoutMs) {
        log = PartitionLog.open(dir, 1 << 20);
        return new Partition(1, 1, List.of(1, 2, 3), log, 2, LAG_MS, produceTimeoutMs, clock);
    }

    @AfterEach
    void close() throws IOException {
        log.close();
    }

    void fetch(Partition p, int replica, long offset) {
        p.onFollowerFetch(replica, offset, clock.millis());
    }

    @Test
    void theHighWatermarkMovesOneFollowerFetchAfterTheCopyLands() throws Exception {
        Partition p = leader(30_000);
        p.produce(Batches.of(-1, 0, 1000), false);
        fetch(p, 2, 1000);
        fetch(p, 3, 1000);
        assertThat(p.highWatermark()).isEqualTo(1000);

        // Moment 1: the batch 1,000..1,009 is appended on the leader; the producer (acks=all) waits.
        CompletableFuture<Long> ack = p.produce(Batches.of(-1, 0, 10), true);
        assertThat(log.endOffset()).isEqualTo(1010);
        assertThat(p.highWatermark()).isEqualTo(1000);
        // Moment 2: both followers fetch from 1,000 and get the batch. The leader can't know they appended it.
        fetch(p, 2, 1000);
        fetch(p, 3, 1000);
        assertThat(p.highWatermark()).isEqualTo(1000);
        assertThat(ack).isNotDone();
        // Moment 3: their next fetch asks for 1,010, which tells the leader they have the batch.
        fetch(p, 2, 1010);
        assertThat(ack).isNotDone();                                   // broker 3 is in the ISR and hasn't said so
        fetch(p, 3, 1010);
        assertThat(p.highWatermark()).isEqualTo(1010);
        assertThat(ack).isCompletedWithValue(1000L);
        assertThat(PartitionLogTest.read(log, 1000, 1 << 20, p.highWatermark())).hasSize(1);   // consumers see it now
    }

    @Test
    void aDeadFollowerLeavesTheIsrAfterTheLagTimeAndBelowMinIsrWritesAreRefused() throws Exception {
        Partition p = leader(60_000);
        // Broker 3 stops fetching. Its last fetch said it had everything, so it stays in the ISR for 30 s,
        // and an acks=all write waits until the leader drops it.
        CompletableFuture<Long> ack = p.produce(Batches.of(-1, 0, 100), true);
        fetch(p, 2, 100);
        assertThat(ack).isNotDone();
        clock.advance(LAG_MS);
        p.maybeShrinkIsr(clock.millis());
        assertThat(p.status().isr()).containsExactly(1, 2, 3);         // exactly 30 s: still in sync
        clock.advance(1);
        fetch(p, 2, 100);
        p.maybeShrinkIsr(clock.millis());
        assertThat(p.status().isr()).containsExactly(1, 2);
        assertThat(ack).isCompletedWithValue(0L);                     // removing the laggard moved the HW
        assertThat(p.highWatermark()).isEqualTo(100);

        p.produce(Batches.of(-1, 0, 50), true);                        // 2 in sync: still accepted
        fetch(p, 2, 150);
        assertThat(p.highWatermark()).isEqualTo(150);

        // Zone B goes too: broker 2 stops fetching, and the ISR is the leader alone.
        clock.advance(LAG_MS + 1);
        p.maybeShrinkIsr(clock.millis());
        assertThat(p.status().isr()).containsExactly(1);
        assertThatThrownBy(() -> p.produce(Batches.of(-1, 0, 20), true))
                .extracting(e -> ((MqException) e).code()).isEqualTo(ErrorCode.NOT_ENOUGH_REPLICAS);
        assertThat(log.endOffset()).isEqualTo(150);                    // refused before the append

        // acks=1 is still accepted, but with one copy nothing new commits: consumers can't see it.
        assertThat(p.produce(Batches.of(-1, 0, 20), false)).isCompletedWithValue(150L);
        assertThat(p.highWatermark()).isEqualTo(150);

        // Broker 2 returns at 150 (= the high watermark): it rejoins, and the HW follows it to the log end.
        fetch(p, 2, 150);
        assertThat(p.status().isr()).containsExactly(1, 2);
        assertThat(p.highWatermark()).isEqualTo(150);
        fetch(p, 2, 170);
        assertThat(p.highWatermark()).isEqualTo(170);
    }

    @Test
    void aFollowerAlwaysOneBatchBehindUnderSteadyLoadStaysInSync() {
        Partition p = leader(30_000);
        // For 60 s a batch arrives every second, and broker 2 always fetches what existed at its previous
        // fetch: it is never at the log end when it asks, yet it never falls further behind. Broker 3 is silent.
        long previousEnd = 0;
        for (int s = 0; s < 60; s++) {
            clock.advance(1000);
            p.produce(Batches.of(-1, 0, 10), false);
            fetch(p, 2, previousEnd);
            previousEnd = log.endOffset();                             // what it received: its next fetch offset
            p.maybeShrinkIsr(clock.millis());
        }
        assertThat(p.status().isr()).containsExactly(1, 2);
        assertThat(p.status().followers().get(2).msSinceCaughtUp()).isLessThanOrEqualTo(2000);
    }

    @Test
    void aTimedOutProduceIsSafeToRetry() throws Exception {
        Partition p = leader(50);                                     // a 50 ms request timeout (real time)
        CompletableFuture<Long> first = p.produce(Batches.of(4711, 0, 10), true);
        assertThatThrownBy(() -> first.get(5, TimeUnit.SECONDS))
                .isInstanceOf(ExecutionException.class)
                .cause().extracting(e -> ((MqException) e).code()).isEqualTo(ErrorCode.REQUEST_TIMED_OUT);
        assertThat(log.endOffset()).isEqualTo(10);                    // it was appended, just not replicated in time

        fetch(p, 2, 10);
        fetch(p, 3, 10);
        CompletableFuture<Long> retry = p.produce(Batches.of(4711, 0, 10), true);
        assertThat(retry).isCompletedWithValue(0L);                   // same offset, already committed
        assertThat(log.endOffset()).isEqualTo(10);                    // stored once
    }
}
