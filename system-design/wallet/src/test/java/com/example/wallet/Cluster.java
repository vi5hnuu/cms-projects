package com.example.wallet;

import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/** N real partitions in a temporary folder, on a hand-moved clock, plus money totals across them. */
final class Cluster implements AutoCloseable {
    final TestClock clock = new TestClock(Instant.parse("2026-12-01T09:00:00Z"));
    final List<Partition> partitions = new ArrayList<>();

    Cluster(Path dir, int count) {
        for (int i = 0; i < count; i++) {
            Partition p = new Partition(i, dir, clock, Duration.ofSeconds(5));
            p.start();
            partitions.add(p);
        }
    }

    Partitions map() {
        return new Partitions(partitions);
    }

    Partition of(String wallet) {
        return (Partition) map().of(wallet);
    }

    long wallets() {
        return partitions.stream().mapToLong(p -> p.totals().balances()).sum();
    }

    long inFlight() {
        return partitions.stream().mapToLong(p -> p.totals().transit()).sum();
    }

    long toppedUp() {
        return partitions.stream().mapToLong(p -> p.totals().topUps()).sum();
    }

    /** Every event of every partition, read back from the durable logs. */
    List<Event> allEvents() {
        return partitions.stream().flatMap(p -> p.durableEvents().stream()).toList();
    }

    @Override
    public void close() {
        partitions.forEach(Partition::close);
    }
}
