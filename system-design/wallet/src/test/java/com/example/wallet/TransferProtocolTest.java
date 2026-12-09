package com.example.wallet;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.wallet.FlakyNetwork.Fault;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.function.Function;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Article 347's walk of one transfer, a failure at each step, on event-sourced partitions.
 * w_10482 (EUR 50.00) and w_77215 (EUR 20.00) live on different partitions; total EUR 70.00.
 */
class TransferProtocolTest {
    static final String SENDER = "w_10482";
    static final String FRIEND = "w_77215";
    static final TransferCommand DINNER = new TransferCommand(SENDER, FRIEND, 1840, "k-7c1e");
    static final String TID = TransferIds.transfer(SENDER, "k-7c1e");

    @TempDir Path dir;
    Cluster cluster;
    RecoveryJob recovery;

    @BeforeEach
    void setUp() {
        cluster = new Cluster(dir, 4);
        cluster.of(SENDER).open(SENDER);
        cluster.of(FRIEND).open(FRIEND);
        cluster.of(SENDER).topUp("tu_1", SENDER, 5000);
        cluster.of(FRIEND).topUp("tu_2", FRIEND, 2000);
        recovery = new RecoveryJob(cluster.map(), coordinator(cluster.map()), cluster.clock);
    }

    @AfterEach
    void tearDown() {
        cluster.close();
    }

    TransferCoordinator coordinator(Partitions partitions) {
        return new TransferCoordinator(partitions, new Retry(3, Duration.ZERO));
    }

    /** The real partitions behind a network that applies {@code faults} to every call. */
    TransferCoordinator flaky(Function<String, Fault> faults, List<Runnable> late) {
        return coordinator(new Partitions(cluster.partitions.stream()
                .map(p -> new FlakyNetwork(p, faults, late)).toList()));
    }

    void assertBalances(long sender, long friend, long inFlight) {
        assertThat(cluster.of(SENDER).balance(SENDER)).hasValue(sender);
        assertThat(cluster.of(FRIEND).balance(FRIEND)).hasValue(friend);
        assertThat(cluster.inFlight()).isEqualTo(inFlight);
        assertThat(cluster.wallets() + cluster.inFlight()).isEqualTo(7000);   // the invariant, at every step
    }

    WalletState.Status record() {
        return cluster.of(SENDER).status(TID).orElseThrow().status();
    }

    @Test
    void coordinatorDiesAfterTheDebit_recoveryFinishesIt() {
        TransferCoordinator dying = flaky(call -> call.equals("debit") ? Fault.COORDINATOR_DIES : Fault.NONE,
                new ArrayList<>());
        try {
            dying.transfer(DINNER);
        } catch (FlakyNetwork.CoordinatorDied expected) {
            // it remembers nothing; the record is in the sender partition's state
        }
        assertBalances(3160, 2000, 1840);
        assertThat(record()).isEqualTo(WalletState.Status.DEBITED);

        assertThat(recovery.runOnce()).isZero();             // not stuck yet: younger than 5 s
        cluster.clock.advance(Duration.ofSeconds(6));
        assertThat(recovery.runOnce()).isEqualTo(1);
        assertBalances(3160, 3840, 0);
        awaitFinished();
    }

    @Test
    void coordinatorDiesAfterTheCredit_theRepeatedCreditIsANoOp() {
        TransferCoordinator dying = flaky(call -> call.equals("credit") ? Fault.COORDINATOR_DIES : Fault.NONE,
                new ArrayList<>());
        try {
            dying.transfer(DINNER);
        } catch (FlakyNetwork.CoordinatorDied expected) {
            // credited, but never finished
        }
        assertBalances(3160, 3840, 0);
        cluster.clock.advance(Duration.ofSeconds(6));
        assertThat(recovery.runOnce()).isEqualTo(1);         // credits again: same answer, no event
        assertBalances(3160, 3840, 0);
        awaitFinished();
        assertThat(cluster.allEvents().stream().filter(e -> e instanceof Event.Credited).count()).isEqualTo(1);
    }

    @Test
    void lostRepliesAreRetriedWithoutDoubleMoves() {
        int[] n = {0};
        TransferCoordinator lossy = flaky(call -> n[0]++ % 2 == 0 ? Fault.LOST_REPLY : Fault.NONE, new ArrayList<>());
        assertThat(lossy.transfer(DINNER).status()).isEqualTo(TransferResult.Status.COMPLETED);
        assertBalances(3160, 3840, 0);
    }

    @Test
    void receiverRefuses_theDebitIsRefunded_andARetryGetsTheSameAnswer() {
        TransferCommand toClosed = new TransferCommand(SENDER, "w_closed", 1840, "k-1");
        TransferCoordinator coordinator = coordinator(cluster.map());
        TransferResult result = coordinator.transfer(toClosed);
        assertThat(result.reason()).isEqualTo("receiver_unavailable");
        assertThat(cluster.of(SENDER).balance(SENDER)).hasValue(5000L);
        assertThat(cluster.inFlight()).isZero();
        assertThat(coordinator.transfer(toClosed)).isEqualTo(result);
    }

    @Test
    void aLateDebitAfterTheAbortIsRefused() {
        List<Runnable> late = new ArrayList<>();
        TransferCoordinator slowSender = flaky(call -> call.equals("debit") ? Fault.LATE : Fault.NONE, late);
        TransferResult result = slowSender.transfer(DINNER);  // three debits delayed, then an abort
        assertThat(result).isEqualTo(TransferResult.rejected(TID, "cancelled"));
        assertThat(late).hasSize(3);

        late.forEach(Runnable::run);                          // the delayed debits finally arrive
        assertBalances(5000, 2000, 0);                        // and are refused by the marker
        assertThat(record()).isEqualTo(WalletState.Status.CANCELLED);
        assertThat(coordinator(cluster.map()).transfer(DINNER)).isEqualTo(result); // the user's retry agrees
    }

    @Test
    void anAbortThatFindsTheDebitGoesForward() {
        TransferCoordinator lostDebitReplies = flaky(call -> call.equals("debit") ? Fault.LOST_REPLY : Fault.NONE,
                new ArrayList<>());
        assertThat(lostDebitReplies.transfer(DINNER).status()).isEqualTo(TransferResult.Status.COMPLETED);
        assertBalances(3160, 3840, 0);
    }

    @Test
    void afterThePointOfNoReturnTheTransferNeverGoesBack() {
        Partition friendPartition = cluster.of(FRIEND);
        friendPartition.crash();                               // credits get no answer
        TransferResult result = coordinator(cluster.map()).transfer(DINNER);
        assertThat(result).isEqualTo(TransferResult.pending(TID));   // 202, not a refund
        assertThat(cluster.of(SENDER).balance(SENDER)).hasValue(3160L);
        assertThat(record()).isEqualTo(WalletState.Status.DEBITED);

        friendPartition.start();                               // back, rebuilt from its log
        cluster.clock.advance(Duration.ofSeconds(6));
        assertThat(recovery.runOnce()).isEqualTo(1);
        assertBalances(3160, 3840, 0);
        awaitFinished();
    }

    @Test
    void concurrentDuplicatesMoveTheMoneyOnce() {
        TransferCoordinator coordinator = coordinator(cluster.map());
        List<CompletableFuture<TransferResult>> results = new ArrayList<>();
        try (var pool = Executors.newFixedThreadPool(8)) {
            for (int i = 0; i < 8; i++) {
                results.add(CompletableFuture.supplyAsync(() -> coordinator.transfer(DINNER), pool));
            }
        }
        assertThat(results).allSatisfy(r -> assertThat(r.join()).isEqualTo(TransferResult.completed(TID)));
        assertBalances(3160, 3840, 0);
    }

    private void awaitFinished() {
        // finishLater queued the Finish before this read, and one partition answers in order.
        assertThat(record()).isEqualTo(WalletState.Status.FINISHED);
    }
}
