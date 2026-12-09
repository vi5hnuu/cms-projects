package com.example.wallet;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.wallet.FlakyNetwork.Fault;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.function.Function;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Article 347's four failure classes at scale, on event-sourced partitions (348's last runnable):
 * 3,000 transfers between 40 wallets on 4 partitions, with lost requests and replies, delayed
 * messages, receivers that refuse, a coordinator that dies, and partitions that crash and rebuild
 * from snapshot + log. One seed, so every run sees the same faults.
 */
class TransferFaultsTest {
    static final int WALLETS = 40, TRANSFERS = 3_000;
    static final double P_LOST_REQUEST = 0.03, P_LATE = 0.02, P_LOST_REPLY = 0.03, P_DIES = 0.01;
    static final double P_CLOSED_RECEIVER = 0.03, P_PARTITION_CRASH = 0.01;

    @TempDir Path dir;

    @Test
    void moneyAddsUpAndEveryAnswerIsTrue() {
        Random rnd = new Random(347);
        List<Runnable> late = new ArrayList<>();
        Function<String, Fault> faults = call -> {
            double r = rnd.nextDouble();
            if (r < P_LOST_REQUEST) return Fault.LOST_REQUEST;
            if (r < P_LOST_REQUEST + P_LATE) return Fault.LATE;
            if (r < P_LOST_REQUEST + P_LATE + P_LOST_REPLY) return Fault.LOST_REPLY;
            if (call.equals("debit") && r < P_LOST_REQUEST + P_LATE + P_LOST_REPLY + P_DIES) {
                return Fault.COORDINATOR_DIES;
            }
            return Fault.NONE;
        };

        try (Cluster cluster = new Cluster(dir, 4)) {
            for (int w = 0; w < WALLETS; w++) {
                String id = wallet(w);
                cluster.of(id).open(id);
                cluster.of(id).topUp("tu_" + id, id, 100_00);
            }
            TransferCoordinator coordinator = new TransferCoordinator(new Partitions(cluster.partitions.stream()
                    .map(p -> new FlakyNetwork(p, faults, late)).toList()), new Retry(2, Duration.ZERO)); // 2 tries: some debits end unanswered

            Map<String, TransferResult.Status> told = new HashMap<>();
            int died = 0, crashes = 0;
            for (int i = 0; i < TRANSFERS; i++) {
                cluster.clock.advance(Duration.ofMillis(100));
                String from = wallet(rnd.nextInt(WALLETS));
                String to = rnd.nextDouble() < P_CLOSED_RECEIVER ? "w_closed_" + i : wallet(rnd.nextInt(WALLETS));
                if (to.equals(from)) {
                    continue;
                }
                try {
                    TransferResult r = coordinator.transfer(new TransferCommand(from, to, 1 + rnd.nextInt(30_00), "k-" + i));
                    told.put(r.transferId(), r.status());
                } catch (FlakyNetwork.CoordinatorDied e) {
                    died++;
                }
                if (rnd.nextDouble() < P_PARTITION_CRASH) {
                    Partition victim = cluster.partitions.get(rnd.nextInt(cluster.partitions.size()));
                    victim.crash();
                    victim.start();                              // rebuilt from snapshot + log
                    crashes++;
                }
                if (i % 50 == 49) {                              // delayed messages land much later
                    deliver(late);
                }
                if (i % 500 == 0) {                              // the invariant holds at any moment
                    assertThat(cluster.wallets() + cluster.inFlight()).isEqualTo(cluster.toppedUp());
                }
            }
            deliver(late);
            long inFlightBeforeRecovery = cluster.inFlight();

            cluster.clock.advance(Duration.ofSeconds(6));        // recovery, over a healthy network
            int recovered = new RecoveryJob(cluster.map(), new TransferCoordinator(cluster.map(),
                    new Retry(3, Duration.ZERO)), cluster.clock).runOnce();

            // 1. Nothing stuck, nothing created or destroyed.
            assertThat(cluster.inFlight()).isZero();
            assertThat(cluster.wallets()).isEqualTo(cluster.toppedUp()).isEqualTo(WALLETS * 100_00L);
            for (Partition p : cluster.partitions) {
                assertThat(p.pendingBefore(Long.MAX_VALUE)).isEmpty();
            }

            // 2. Nothing applied twice: at most one debit and one credit per transfer ID.
            List<Event> events = cluster.allEvents();
            Map<String, Integer> debits = count(events, Event.Debited.class);
            Map<String, Integer> credits = count(events, Event.Credited.class);
            assertThat(debits.values()).allMatch(n -> n == 1);
            assertThat(credits.values()).allMatch(n -> n == 1);

            // 3. Nobody told "rejected" was paid; everybody told "completed" was.
            Set<String> refunded = new HashSet<>();
            events.stream().filter(e -> e instanceof Event.Cancelled c && c.refund() > 0)
                    .forEach(e -> refunded.add(((Event.Cancelled) e).transferId()));
            told.forEach((id, status) -> {
                switch (status) {
                    case REJECTED -> {
                        assertThat(credits).doesNotContainKey(id);
                        assertThat(!debits.containsKey(id) || refunded.contains(id)).isTrue();
                    }
                    case COMPLETED -> assertThat(credits).containsKey(id);
                    case PENDING -> assertThat(credits.containsKey(id) || refunded.contains(id)).isTrue();
                }
            });

            // 4. Replay: each partition's live state equals a replay of its log from the start.
            for (Partition p : cluster.partitions) {
                WalletState replayed = new WalletState();
                p.durableEvents().forEach(replayed::apply);
                assertThat(replayed.hash()).isEqualTo(p.totals().hash());
            }

            // The faults really happened (otherwise the checks above prove little).
            long rejected = told.values().stream().filter(s -> s == TransferResult.Status.REJECTED).count();
            long pending = told.values().stream().filter(s -> s == TransferResult.Status.PENDING).count();
            System.out.printf("told: %d completed, %d rejected, %d pending; coordinator died %d times;"
                            + " %d partition crashes; in flight before recovery %d cents; recovered %d%n",
                    told.size() - rejected - pending, rejected, pending, died, crashes, inFlightBeforeRecovery,
                    recovered);
            assertThat(died).isPositive();
            assertThat(crashes).isPositive();
            assertThat(recovered).isPositive();
            assertThat(refunded).isNotEmpty();
            assertThat(events.stream().filter(e -> e instanceof Event.Cancelled c && c.refund() == 0)).isNotEmpty();
        }
    }

    private static String wallet(int i) {
        return "w_%02d".formatted(i);
    }

    private static void deliver(List<Runnable> late) {
        List<Runnable> now = new ArrayList<>(late);
        late.clear();
        now.forEach(Runnable::run);
    }

    private static Map<String, Integer> count(List<Event> events, Class<? extends Event> type) {
        Map<String, Integer> counts = new HashMap<>();
        for (Event e : events) {
            if (type.isInstance(e)) {
                String id = e instanceof Event.Debited d ? d.transferId() : ((Event.Credited) e).transferId();
                counts.merge(id, 1, Integer::sum);
            }
        }
        return counts;
    }
}
