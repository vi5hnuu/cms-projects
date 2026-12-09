package com.example.wallet;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/** The partition map: wallet ID to partition, by hash. */
public final class Partitions implements AutoCloseable {
    private final List<? extends PartitionClient> clients;

    public Partitions(List<? extends PartitionClient> clients) {
        this.clients = List.copyOf(clients);
    }

    public static Partitions start(int count, Path dir, Clock clock, Duration callTimeout) {
        try {
            Files.createDirectories(dir);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        List<Partition> started = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            Partition p = new Partition(i, dir, clock, callTimeout);
            p.start();
            started.add(p);
        }
        return new Partitions(started);
    }

    public PartitionClient of(String wallet) {
        return clients.get(Math.floorMod(wallet.hashCode(), clients.size()));
    }

    public List<? extends PartitionClient> all() {
        return clients;
    }

    @Override
    public void close() {
        for (PartitionClient c : clients) {
            if (c instanceof AutoCloseable closeable) {
                try {
                    closeable.close();
                } catch (Exception ignored) {
                    // shutting down
                }
            }
        }
    }
}
