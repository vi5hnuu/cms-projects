package com.example.kvstore.storage;

import com.example.kvstore.model.Sibling;
import com.example.kvstore.model.StoredRecord;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class LogStoreTest {

    @TempDir
    Path dir;

    static StoredRecord value(String v, long ts) {
        return new StoredRecord(List.of(new Sibling(v, null, ts, "n1", ts, 0)), null);
    }

    @Test
    void reopeningRebuildsTheIndexFromTheLog() {
        Path file = dir.resolve("data.log");
        try (LogStore log = new LogStore(file, false)) {
            log.put("a", value("1", 1));
            log.put("b", value("2", 2));
            log.put("a", value("3", 3));
            log.remove("b");
        }
        try (LogStore log = new LogStore(file, false)) {
            assertThat(log.keys()).containsExactly("a");
            assertThat(log.get("a")).isEqualTo(value("3", 3));
            assertThat(log.truncatedBytes()).isZero();
        }
    }

    @Test
    void aTornLastEntryIsCutOffAndEverythingBeforeItSurvives() throws Exception {
        Path file = dir.resolve("data.log");
        try (LogStore log = new LogStore(file, true)) {
            log.put("a", value("1", 1));
            log.put("b", value("2", 2));
        }
        long good = Files.size(file);
        // A crash in the middle of an append: a header promising 200 bytes, followed by only 5.
        Files.write(file, new byte[]{0, 0, 0, (byte) 200, 1, 2, 3, 4, 'g', 'a', 'r', 'b', 'a'}, StandardOpenOption.APPEND);
        try (LogStore log = new LogStore(file, false)) {
            assertThat(log.truncatedBytes()).isEqualTo(13);
            assertThat(log.keys()).containsExactly("a", "b");
            log.put("c", value("3", 3));   // appends go after the last good entry
        }
        assertThat(Files.size(file)).isGreaterThan(good);
        try (LogStore log = new LogStore(file, false)) {
            assertThat(log.keys()).containsExactly("a", "b", "c");
        }
    }

    @Test
    void aCorruptedEntryFailsItsChecksum() throws Exception {
        Path file = dir.resolve("data.log");
        try (LogStore log = new LogStore(file, false)) {
            log.put("a", value("1", 1));
            log.put("b", value("2", 2));
        }
        byte[] bytes = Files.readAllBytes(file);
        bytes[bytes.length - 3] ^= 0x20;   // flip a bit inside the last entry's payload
        Files.write(file, bytes);
        try (LogStore log = new LogStore(file, false)) {
            assertThat(log.keys()).containsExactly("a");
        }
    }

    @Test
    void compactionKeepsOnlyTheLatestVersionAndDropsPurgeableTombstones() {
        Clock clock = Clock.fixed(Instant.ofEpochMilli(10_000_000), ZoneOffset.UTC);
        try (ReplicaStore store = new ReplicaStore(new LogStore(dir.resolve("data.log"), false), clock, Duration.ofHours(1))) {
            for (int i = 1; i <= 100; i++) {
                store.apply("shadow:m-4471:reported", value("seq " + i, i));   // overwritten every 15 minutes
            }
            store.apply("receipt:u-1", new StoredRecord(List.of(new Sibling(null, null, 5, "n1", 5, 0)), null)); // old deletion
            store.apply("receipt:u-2", value("fresh", 9_999_999));

            LogStore.CompactionResult r = store.compact();

            assertThat(r.keysBefore()).isEqualTo(3);
            assertThat(r.keysAfter()).isEqualTo(2);
            assertThat(r.bytesAfter()).isLessThan(r.bytesBefore() / 20);
            assertThat(store.get("shadow:m-4471:reported").liveValues(clock.millis())).containsExactly("seq 100");
            assertThat(store.get("receipt:u-1")).isNull();
        }
    }

    @Test
    void aMergeThatChangesNothingAppendsNothing() {
        try (ReplicaStore store = new ReplicaStore(new LogStore(dir.resolve("data.log"), false), Clock.systemUTC(), Duration.ofHours(1))) {
            store.apply("k", value("new", 2));
            long size = store.log().fileSize();
            store.apply("k", value("old", 1));   // a late hint with an older timestamp
            store.apply("k", value("new", 2));   // a repeated delivery
            assertThat(store.log().fileSize()).isEqualTo(size);
            assertThat(store.get("k").liveValues(0)).containsExactly("new");
        }
    }
}
