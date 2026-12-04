package com.example.kvstore.storage;

import com.example.kvstore.model.StoredRecord;

import java.time.Clock;
import java.time.Duration;
import java.util.Objects;
import java.util.Set;

/** One replica's data: every incoming copy of a key is merged with the local one before it is stored. */
public final class ReplicaStore implements AutoCloseable {

    private final LogStore log;
    private final Clock clock;
    private final Duration tombstoneGrace;

    public ReplicaStore(LogStore log, Clock clock, Duration tombstoneGrace) {
        this.log = log;
        this.clock = clock;
        this.tombstoneGrace = tombstoneGrace;
    }

    /** Merges and stores; returns the merged record. A write that changes nothing appends nothing. */
    public synchronized StoredRecord apply(String key, StoredRecord incoming) {
        StoredRecord local = log.get(key);
        StoredRecord merged = StoredRecord.merge(local, incoming);
        if (merged != null && !Objects.equals(merged, local)) {
            log.put(key, merged);
        }
        return merged;
    }

    public synchronized StoredRecord get(String key) {
        return log.get(key);
    }

    public Set<String> keys() {
        return log.keys();
    }

    public LogStore log() {
        return log;
    }

    /** Compaction: keeps the latest entry per key and drops tombstones and expired values past the grace period. */
    public synchronized LogStore.CompactionResult compact() {
        long now = clock.millis();
        return log.compact((key, rec) -> rec.withoutPurgeable(now, tombstoneGrace.toMillis()));
    }

    @Override
    public void close() {
        log.close();
    }
}
