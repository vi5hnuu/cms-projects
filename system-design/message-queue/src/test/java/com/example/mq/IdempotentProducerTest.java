package com.example.mq;

import java.io.IOException;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Article 323, "Retries without duplicates": the same three scenarios as the article's program, on the real
 * append path. Producer 4711 sends batches of 10 records: sequences 0, 10, 20, ...
 */
class IdempotentProducerTest {
    @TempDir Path dir;

    @Test
    void aRetryAfterALostAckGetsTheOriginalOffsetAndStoresNothing() throws IOException {
        try (PartitionLog log = PartitionLog.open(dir, 1 << 20)) {
            for (int seq = 0; seq <= 60; seq += 10) assertThat(log.append(Batches.of(4711, seq, 10), 0)).isEqualTo(seq);
            assertThat(log.append(Batches.of(4711, 20, 10), 0)).isEqualTo(20);   // retry of batch 3, 4 newer in between
            assertThat(log.endOffset()).isEqualTo(70);                           // 7 batches, no duplicate
        }
    }

    @Test
    void aRetryOlderThanTheFiveBatchWindowIsRefused() throws IOException {
        try (PartitionLog log = PartitionLog.open(dir, 1 << 20)) {
            for (int seq = 0; seq <= 70; seq += 10) log.append(Batches.of(4711, seq, 10), 0);
            assertThatThrownBy(() -> log.append(Batches.of(4711, 20, 10), 0))   // 5 newer batches: forgotten
                    .isInstanceOf(MqException.class)
                    .hasMessageContaining("expected sequence 80")
                    .extracting(e -> ((MqException) e).code()).isEqualTo(ErrorCode.OUT_OF_ORDER_SEQUENCE);
            assertThat(log.endOffset()).isEqualTo(80);
        }
    }

    @Test
    void aGapIsRefusedSoRetriesCannotReorder() throws IOException {
        try (PartitionLog log = PartitionLog.open(dir, 1 << 20)) {
            log.append(Batches.of(4711, 0, 10), 0);
            log.append(Batches.of(4711, 10, 10), 0);
            assertThatThrownBy(() -> log.append(Batches.of(4711, 30, 10), 0))   // batch 4 overtook the lost batch 3
                    .hasMessageContaining("expected sequence 20");
            assertThat(log.append(Batches.of(4711, 20, 10), 0)).isEqualTo(20);  // batch 3, retried
            assertThat(log.append(Batches.of(4711, 30, 10), 0)).isEqualTo(30);  // batch 4, retried: order kept
            assertThat(log.endOffset()).isEqualTo(40);
        }
    }

    @Test
    void anOlderProducerEpochIsFencedAndANewEpochStartsAtZero() throws IOException {
        try (PartitionLog log = PartitionLog.open(dir, 1 << 20)) {
            log.append(Batches.of(4711, (short) 0, 0, 10, 20), 0);
            assertThat(log.append(Batches.of(4711, (short) 1, 0, 10, 20), 0)).isEqualTo(10);   // replacement instance
            assertThatThrownBy(() -> log.append(Batches.of(4711, (short) 0, 10, 10, 20), 0))   // the old instance
                    .extracting(e -> ((MqException) e).code()).isEqualTo(ErrorCode.INVALID_PRODUCER_EPOCH);
            assertThatThrownBy(() -> log.append(Batches.of(4712, (short) 0, 5, 10, 20), 0))    // unknown producer, seq 5
                    .extracting(e -> ((MqException) e).code()).isEqualTo(ErrorCode.OUT_OF_ORDER_SEQUENCE);
        }
    }

    @Test
    void withoutAProducerIdARetryIsStoredTwice() throws IOException {
        try (PartitionLog log = PartitionLog.open(dir, 1 << 20)) {
            assertThat(log.append(Batches.of(-1, 0, 10), 0)).isZero();
            assertThat(log.append(Batches.of(-1, 0, 10), 0)).isEqualTo(10);   // the same batch again: a duplicate
        }
    }
}
