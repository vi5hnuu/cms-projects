package com.example.wallet;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Part 1's dinner scenario on event-sourced partitions (348's first runnable): same balances,
 * retries answered from the record, refusals recorded, and past balances by replay.
 */
class DinnerScenarioTest {
    @TempDir Path dir;
    Cluster cluster;
    TransferCoordinator coordinator;

    @BeforeEach
    void setUp() {
        cluster = new Cluster(dir, 4);
        coordinator = new TransferCoordinator(cluster.map(), new Retry(3, Duration.ZERO));
        for (String w : new String[] {"w_10482", "w_77215", "w_shop_3391"}) {
            cluster.of(w).open(w);
        }
        cluster.clock.set("2026-12-01T09:00:00Z");
        cluster.of("w_10482").topUp(TransferIds.topUp("w_10482", "top_501_1"), "w_10482", 5000);
        cluster.clock.set("2026-12-01T09:30:00Z");
        cluster.of("w_77215").topUp(TransferIds.topUp("w_77215", "top_502_1"), "w_77215", 2000);
    }

    @AfterEach
    void tearDown() {
        cluster.close();
    }

    @Test
    void theThreeWalletsLiveOnThreeDifferentPartitions() {
        assertThat(cluster.of("w_10482")).isNotSameAs(cluster.of("w_77215"));
        assertThat(cluster.of("w_77215")).isNotSameAs(cluster.of("w_shop_3391"));
        assertThat(cluster.of("w_10482")).isNotSameAs(cluster.of("w_shop_3391"));
    }

    @Test
    void dinnerRetryReusedKeyRefusalAndCoffee() {
        cluster.clock.set("2026-12-01T20:15:00Z");
        TransferResult dinner = coordinator.transfer(new TransferCommand("w_10482", "w_77215", 1840, "k-7c1e"));
        assertThat(dinner.status()).isEqualTo(TransferResult.Status.COMPLETED);

        cluster.clock.set("2026-12-01T20:15:04Z");                       // the app retries: same answer
        assertThat(coordinator.transfer(new TransferCommand("w_10482", "w_77215", 1840, "k-7c1e")))
                .isEqualTo(dinner);

        cluster.clock.set("2026-12-01T20:16:00Z");                       // same key, different amount
        assertThat(coordinator.transfer(new TransferCommand("w_10482", "w_77215", 2000, "k-7c1e")))
                .isEqualTo(TransferResult.rejected(dinner.transferId(), "idempotency_key_reused"));

        cluster.clock.set("2026-12-02T08:04:00Z");                       // EUR 45.00 from EUR 38.40
        TransferResult refused = coordinator.transfer(new TransferCommand("w_77215", "w_shop_3391", 4500, "k-9a40"));
        assertThat(refused.reason()).isEqualTo("insufficient_funds");
        assertThat(cluster.of("w_77215").status(refused.transferId()).orElseThrow().status())
                .isEqualTo(WalletState.Status.REJECTED_FUNDS);            // the refusal is recorded

        cluster.clock.set("2026-12-02T08:05:00Z");
        TransferResult coffee = coordinator.transfer(new TransferCommand("w_77215", "w_shop_3391", 380, "k-9a41"));
        assertThat(coffee.status()).isEqualTo(TransferResult.Status.COMPLETED);

        assertThat(cluster.of("w_10482").balance("w_10482")).hasValue(3160L);
        assertThat(cluster.of("w_77215").balance("w_77215")).hasValue(3460L);
        assertThat(cluster.of("w_shop_3391").balance("w_shop_3391")).hasValue(380L);
        assertThat(cluster.wallets()).isEqualTo(cluster.toppedUp());
        assertThat(cluster.inFlight()).isZero();

        // Reproducibility: any past balance, by replaying the events stamped before that moment.
        assertThat(balanceAt("w_77215", "2026-12-02T00:00:00Z")).isEqualTo(3840L);
        assertThat(balanceAt("w_shop_3391", "2026-12-02T08:04:30Z")).isEqualTo(0L);
        assertThat(balanceAt("w_10482", "2026-12-01T20:15:00Z")).isEqualTo(5000L);
    }

    @Test
    void retriesAndRefusalsWriteNoNewMoneyEvents() {
        cluster.clock.set("2026-12-01T20:15:00Z");
        for (int i = 0; i < 5; i++) {
            coordinator.transfer(new TransferCommand("w_10482", "w_77215", 1840, "k-7c1e"));
        }
        long debits = cluster.allEvents().stream().filter(e -> e instanceof Event.Debited).count();
        long credits = cluster.allEvents().stream().filter(e -> e instanceof Event.Credited).count();
        assertThat(debits).isEqualTo(1);
        assertThat(credits).isEqualTo(1);
    }

    private long balanceAt(String wallet, String iso) {
        return Replay.balanceAt(cluster.of(wallet).durableEvents(), wallet, Instant.parse(iso).toEpochMilli())
                .orElseThrow();
    }
}
