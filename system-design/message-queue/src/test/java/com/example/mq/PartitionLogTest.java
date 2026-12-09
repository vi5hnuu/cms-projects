package com.example.mq;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.channels.WritableByteChannel;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;
import java.util.Random;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/** Article 323, deep dives 1 and 3: segments, the sparse index, reads bounded by the high watermark, recovery. */
class PartitionLogTest {
    @TempDir Path dir;

    static List<RecordBatch> read(PartitionLog log, long from, int maxBytes, long upTo) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        log.read(from, maxBytes, upTo, Channels.newChannel(out));
        return RecordBatch.readAll(ByteBuffer.wrap(out.toByteArray()));
    }

    @Test
    void segmentsRollAndTheSparseIndexFindsTheBatchContainingAnyOffset() throws IOException {
        Random rng = new Random(323);
        try (PartitionLog log = PartitionLog.open(dir, 256 * 1024)) {
            long total = 0;
            for (int i = 0; i < 600; i++) {
                RecordBatch b = Batches.of(-1, (short) 0, 0, 1 + rng.nextInt(16), 50 + rng.nextInt(400));
                total += b.sizeInBytes();
                log.append(b, 0);
            }
            List<PartitionLog.SegmentInfo> segs = log.segments();
            assertThat(segs).hasSizeGreaterThan(3);
            long entries = 0;
            for (PartitionLog.SegmentInfo s : segs) {
                assertThat(s.file()).isEqualTo("%020d.log".formatted(s.baseOffset()));   // named after the first offset
                assertThat(s.sizeInBytes()).isLessThanOrEqualTo(256 * 1024);
                assertThat(dir.resolve(s.file())).exists();
                entries += s.indexEntries();
            }
            // Sparse: about one 8-byte entry per 4 KiB of log, far fewer than the batches (600) or records.
            assertThat(entries).isBetween(total / 4096 / 2, total / 4096 + segs.size());

            for (int i = 0; i < 500; i++) {
                long offset = rng.nextLong(log.endOffset());
                List<RecordBatch> got = read(log, offset, 1, log.endOffset());   // maxBytes 1: still one whole batch
                assertThat(got).hasSize(1);
                assertThat(got.getFirst().baseOffset()).isLessThanOrEqualTo(offset);
                assertThat(got.getFirst().lastOffset()).isGreaterThanOrEqualTo(offset);
                assertThat(got.getFirst().isValid()).isTrue();                      // the stored bytes, CRC intact
            }
        }
    }

    @Test
    void readsStopBelowTheHighWatermarkAndSendWholeBatches() throws IOException {
        try (PartitionLog log = PartitionLog.open(dir, 1 << 20)) {
            for (int seq = 0; seq < 50; seq += 10) log.append(Batches.of(7, seq, 10), 0);   // offsets 0..49

            assertThat(read(log, 0, 1 << 20, 30)).extracting(RecordBatch::baseOffset).containsExactly(0L, 10L, 20L);
            assertThat(read(log, 25, 1 << 20, 50)).extracting(RecordBatch::baseOffset).containsExactly(20L, 30L, 40L);
            assertThat(read(log, 30, 1 << 20, 30)).isEmpty();                     // nothing committed there yet
            assertThat(read(log, 50, 1 << 20, 50)).isEmpty();                     // the log end: empty, not an error
        }
    }

    @Test
    void aSocketThatTakesFewBytesPerCallStillGetsEveryByte() throws IOException {
        try (PartitionLog log = PartitionLog.open(dir, 1 << 20)) {
            for (int seq = 0; seq < 400; seq += 10) log.append(Batches.of(7, (short) 0, seq, 10, 200), 0);
            ByteArrayOutputStream all = new ByteArrayOutputStream();
            long sent = log.read(0, 1 << 20, log.endOffset(), slowSocket(all, 1000));
            assertThat(sent).isEqualTo(all.size()).isGreaterThan(50_000);
            assertThat(RecordBatch.readAll(ByteBuffer.wrap(all.toByteArray()))).hasSize(40);
        }
    }

    /** Like a non-blocking socket with a small send buffer: each write accepts at most n bytes. */
    static WritableByteChannel slowSocket(ByteArrayOutputStream sink, int n) {
        return new WritableByteChannel() {
            public int write(ByteBuffer src) {
                int k = Math.min(n, src.remaining());
                byte[] b = new byte[k];
                src.get(b);
                sink.writeBytes(b);
                return k;
            }
            public boolean isOpen() { return true; }
            public void close() {}
        };
    }

    @Test
    void restartCutsATornTailAndKeepsProducerState() throws IOException {
        try (PartitionLog log = PartitionLog.open(dir, 1 << 20)) {
            for (int seq = 0; seq < 50; seq += 10) log.append(Batches.of(4711, seq, 10), 0);
        }
        // A crash in the middle of a write: half of the next batch reached the file.
        ByteBuffer half = Batches.of(4711, 50, 10).buffer().limit(150);
        try (FileChannel f = FileChannel.open(dir.resolve("%020d.log".formatted(0)), StandardOpenOption.APPEND)) {
            f.write(half);
        }
        try (PartitionLog log = PartitionLog.open(dir, 1 << 20)) {
            assertThat(log.endOffset()).isEqualTo(50);                               // the torn batch is gone
            assertThat(log.append(Batches.of(4711, 40, 10), 0)).isEqualTo(40);       // retry: still a duplicate
            assertThat(log.append(Batches.of(4711, 50, 10), 0)).isEqualTo(50);       // the lost batch, resent
            assertThat(log.endOffset()).isEqualTo(60);
        }
    }

    @Test
    void restartCutsAtACorruptBatchAndDropsLaterSegments() throws IOException {
        long secondBase;
        try (PartitionLog log = PartitionLog.open(dir, 4096)) {
            for (int seq = 0; seq < 100; seq += 10) log.append(Batches.of(9, (short) 0, seq, 10, 100), 0);
            assertThat(log.segments()).hasSizeGreaterThan(2);
            secondBase = log.segments().get(1).baseOffset();
        }
        // Flip one byte inside the first record of segment 2's first batch: its CRC no longer matches.
        try (FileChannel f = FileChannel.open(dir.resolve("%020d.log".formatted(secondBase)), StandardOpenOption.WRITE)) {
            f.write(ByteBuffer.wrap(new byte[] {'#'}), RecordBatch.HEADER_SIZE + 10);
        }
        try (PartitionLog log = PartitionLog.open(dir, 4096)) {
            assertThat(log.endOffset()).isEqualTo(secondBase);
            assertThat(log.segments()).hasSize(2);                                   // segment 2 now empty, the rest deleted
            assertThat(log.segments().get(1).sizeInBytes()).isZero();
        }
    }
}
