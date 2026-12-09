package com.example.wallet;

import com.example.wallet.WalletState.Outgoing;
import java.time.Clock;
import java.time.Duration;
import org.springframework.scheduling.annotation.Scheduled;

/**
 * Finds transfers debited a while ago and not finished (the coordinator died, a credit got no
 * answer, a finish was lost) and pushes each one forward. It reads the partitions' replayed
 * state: there is no coordinator log.
 */
public class RecoveryJob {
    static final Duration STUCK_AFTER = Duration.ofSeconds(5);

    private final Partitions partitions;
    private final TransferCoordinator coordinator;
    private final Clock clock;

    public RecoveryJob(Partitions partitions, TransferCoordinator coordinator, Clock clock) {
        this.partitions = partitions;
        this.coordinator = coordinator;
        this.clock = clock;
    }

    @Scheduled(fixedDelay = 2_000)
    public int runOnce() {
        long before = clock.millis() - STUCK_AFTER.toMillis();
        int pushed = 0;
        for (PartitionClient partition : partitions.all()) {
            try {
                for (Outgoing t : partition.pendingBefore(before)) {
                    coordinator.forward(t.transferId(), t.from(), t.to(), t.cents());
                    pushed++;
                }
            } catch (NoAnswer e) {
                // that partition is down; next run
            }
        }
        return pushed;
    }
}
