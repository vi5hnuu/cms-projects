package com.example.wallet;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** One partition: group commit, replies held until durable, crash recovery, torn tails, snapshots. */
class PartitionTest {
    @TempDir Path dir;
    final TestClock clock = new TestClock(java.time.Instant.parse("2026-12-01T09:00:00Z"));

    /** A partition whose fsync the test can hold back, and which counts fsyncs. */
    static final class GatedPartition extends Partition {
        volatile CountDownLatch disk = new CountDownLatch(0);
        final AtomicInteger syncs = new AtomicInteger();

        GatedPartition(Path dir, Clock clock) {
            super(0, dir, clock, Duration.ofSeconds(10));
        }

        void holdDisk() { disk = new CountDownLatch(1); }

        void releaseDisk() { disk.countDown(); }

        @Override
        protected EventLog openLog(Path path) {
            return new EventLog(path) {
                @Override
                public void sync() {
                    try {
                        disk.await();
                    } catch (InterruptedException e) {
                        throw new IllegalStateException("crashed while waiting for the disk", e);
                    }
                    super.sync();
                    syncs.incrementAndGet();
                }
            };
        }
    }

    @Test
    void theReplyWaitsForTheFsync() throws Exception {
        GatedPartition p = new GatedPartition(dir, clock);
        p.start();
        p.open("w_1");
        p.holdDisk();
        CompletableFuture<TopUpResult> reply = CompletableFuture.supplyAsync(() -> p.topUp("tu_1", "w_1", 5000));
        Thread.sleep(300);                                    // decided and applied, but not on disk
        assertThat(reply).isNotDone();
        p.releaseDisk();
        assertThat(reply.get(5, TimeUnit.SECONDS)).isEqualTo(TopUpResult.TOPPED_UP);
        p.close();
    }

    @Test
    void aCrashBeforeTheFsyncLosesOnlyWhatNobodyWasToldAbout() throws Exception {
        Partition first = new Partition(0, dir, clock, Duration.ofSeconds(10));
        first.start();
        first.open("w_1");
        first.topUp("tu_1", "w_1", 5000);                    // durable and acknowledged
        first.close();

        GatedPartition p = new GatedPartition(dir, clock);
        p.start();
        p.holdDisk();
        CompletableFuture<TopUpResult> reply = CompletableFuture.supplyAsync(() -> p.topUp("tu_2", "w_1", 700));
        Thread.sleep(300);                                    // applied in memory, written, not synced
        p.crash();                                            // power loss: the page cache is gone

        assertThatThrownBy(reply::join).hasCauseInstanceOf(NoAnswer.class);
        Partition restarted = new Partition(0, dir, clock, Duration.ofSeconds(10));
        restarted.start();
        assertThat(restarted.balance("w_1")).hasValue(5000L);   // the acknowledged top-up survived
        assertThat(restarted.topUp("tu_2", "w_1", 700)).isEqualTo(TopUpResult.TOPPED_UP); // the retry is new
        assertThat(restarted.balance("w_1")).hasValue(5700L);
        restarted.close();
    }

    @Test
    void concurrentCommandsShareFsyncs() throws Exception {
        GatedPartition p = new GatedPartition(dir, clock);
        p.start();
        p.open("w_1");
        int before = p.syncs.get();
        List<CompletableFuture<TopUpResult>> replies = new ArrayList<>();
        try (var pool = java.util.concurrent.Executors.newFixedThreadPool(32)) {
            for (int i = 0; i < 2_000; i++) {
                String id = "tu_" + i;
                replies.add(CompletableFuture.supplyAsync(() -> p.topUp(id, "w_1", 1), pool));
            }
            replies.forEach(CompletableFuture::join);
        }
        int syncs = p.syncs.get() - before;
        assertThat(p.balance("w_1")).hasValue(2_000L);
        assertThat(syncs).isLessThan(2_000 / 4);              // group commit: many commands per fsync
        p.close();
    }

    @Test
    void aTornTailIsCutOffAndTheLogContinues() throws IOException {
        Partition p = new Partition(0, dir, clock, Duration.ofSeconds(10));
        p.start();
        p.open("w_1");
        p.topUp("tu_1", "w_1", 5000);
        String hash = p.totals().hash();
        p.close();

        Path log = dir.resolve("partition-0.log");
        String half = EventLog.encode(new Event.ToppedUp("tu_2", "w_1", 999, 0));
        Files.writeString(log, half.substring(0, half.length() / 2), StandardOpenOption.APPEND);

        Partition again = new Partition(0, dir, clock, Duration.ofSeconds(10));
        again.start();
        assertThat(again.totals().hash()).isEqualTo(hash);
        assertThat(again.topUp("tu_3", "w_1", 100)).isEqualTo(TopUpResult.TOPPED_UP);
        assertThat(again.durableEvents()).hasSize(3);       // Opened, ToppedUp, ToppedUp: no garbage between
        again.close();
    }

    @Test
    void snapshotPlusTailEqualsFullReplay() throws IOException {
        Partition p = new Partition(0, dir, clock, Duration.ofSeconds(10));
        p.start();
        p.open("a");
        p.open("b");
        for (int i = 0; i < 2_500; i++) {                     // 2,502 events: snapshots at 1,000 and 2,000 or later
            clock.advance(Duration.ofMillis(10));
            p.topUp("tu_" + i, i % 2 == 0 ? "a" : "b", i);
        }
        String live = p.totals().hash();
        List<Event> events = p.durableEvents();
        p.close();

        Path snapshotFile = dir.resolve("partition-0.snapshot.json");
        Snapshots.Saved saved = new Snapshots(snapshotFile).load().orElseThrow();
        assertThat(saved.position()).isBetween(2_000L, 2_502L);
        WalletState upToSnapshot = new WalletState();
        events.subList(0, (int) saved.position()).forEach(upToSnapshot::apply);
        assertThat(upToSnapshot.hash()).isEqualTo(saved.hash()); // the snapshot is exactly a replay prefix

        WalletState full = new WalletState();
        events.forEach(full::apply);
        assertThat(full.hash()).isEqualTo(live);

        Partition fromSnapshot = new Partition(0, dir, clock, Duration.ofSeconds(10));
        fromSnapshot.start();                                 // snapshot + tail
        assertThat(fromSnapshot.totals().hash()).isEqualTo(live);
        fromSnapshot.close();

        Files.writeString(snapshotFile, Files.readString(snapshotFile).replace("\"a\":", "\"x\":"));
        Partition fromLog = new Partition(0, dir, clock, Duration.ofSeconds(10));
        fromLog.start();                                      // tampered snapshot: ignored, full replay
        assertThat(fromLog.totals().hash()).isEqualTo(live);
        fromLog.close();
    }
}
