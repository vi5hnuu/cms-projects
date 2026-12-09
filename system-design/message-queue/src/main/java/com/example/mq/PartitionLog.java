package com.example.mq;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.channels.WritableByteChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentSkipListMap;
import java.util.stream.Stream;

/**
 * One partition's log on one broker: a directory of segments, of which only the newest (active) one is
 * appended to, plus the producer-state table that makes retries safe.
 */
public class PartitionLog implements AutoCloseable {
    public record SegmentInfo(String file, long baseOffset, int sizeInBytes, int indexEntries) {}

    private final Path dir;
    private final int segmentBytes;
    private final ConcurrentSkipListMap<Long, Segment> segments = new ConcurrentSkipListMap<>();
    private final ProducerStateTable producers = new ProducerStateTable();
    private Segment active;
    private volatile long nextOffset;

    private PartitionLog(Path dir, int segmentBytes) {
        this.dir = dir;
        this.segmentBytes = segmentBytes;
    }

    /** Opens the directory, recovering every segment (CRC check, torn-tail cut) and the producer state. */
    public static PartitionLog open(Path dir, int segmentBytes) {
        PartitionLog log = new PartitionLog(dir, segmentBytes);
        try {
            Files.createDirectories(dir);
            List<Path> files;
            try (Stream<Path> s = Files.list(dir)) {
                files = s.filter(p -> p.getFileName().toString().endsWith(".log")).sorted().toList();
            }
            boolean cut = false;
            for (Path f : files) {
                long base = Long.parseLong(f.getFileName().toString().replace(".log", ""));
                if (cut) { Files.delete(f); continue; }               // everything after a cut is unreachable
                Segment seg = Segment.create(dir, base);
                cut = seg.recover(log.producers::replay);
                log.segments.put(base, seg);
            }
            if (log.segments.isEmpty()) log.segments.put(0L, Segment.create(dir, 0));
            log.active = log.segments.lastEntry().getValue();
            log.nextOffset = log.active.nextOffset();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return log;
    }

    /** The leader's append: sequence check first, offsets only for batches that pass it. */
    synchronized long append(RecordBatch batch, int leaderEpoch) {
        Dedup d = producers.check(batch.producerId(), batch.producerEpoch(),
                                  batch.baseSequence(), batch.lastSequence());
        if (d.isDuplicate()) return d.originalOffset();      // retried batch: same answer, nothing stored
        d.throwIfRejected();                                 // OUT_OF_ORDER_SEQUENCE or fenced epoch
        if (active.sizeInBytes() + batch.sizeInBytes() > segmentBytes) roll();
        long base = nextOffset;
        batch.setBaseOffsetAndEpoch(base, leaderEpoch);      // header fields outside the CRC
        active.append(batch);                                // page cache; sparse index entry every 4 KiB
        producers.record(batch.producerId(), batch.baseSequence(), batch.lastSequence(), base);
        nextOffset = base + batch.recordCount();
        return base;
    }

    /** A follower's append: the leader already assigned offsets and epoch; keep them. */
    synchronized void appendAsFollower(RecordBatch batch) {
        if (!batch.isValid()) throw new MqException(ErrorCode.CORRUPT_MESSAGE, "CRC mismatch");
        if (batch.baseOffset() != nextOffset)
            throw new MqException(ErrorCode.OFFSET_OUT_OF_RANGE, "expected offset " + nextOffset + ", got " + batch.baseOffset());
        if (active.sizeInBytes() + batch.sizeInBytes() > segmentBytes) roll();
        active.append(batch);
        producers.replay(batch);                             // a follower could become leader: keep the state too
        nextOffset = batch.lastOffset() + 1;
    }

    /** Seal the active segment and open a new one named after the next offset. */
    private void roll() {
        if (active.sizeInBytes() == 0) return;               // a batch larger than a segment gets one of its own
        try {
            active = Segment.create(dir, nextOffset);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        segments.put(nextOffset, active);
    }

    /**
     * Sends whole batches from the one containing fromOffset, below upTo (the high watermark for consumers,
     * the log end for followers), from one segment, at most maxBytes (but at least one batch). Returns bytes sent.
     */
    public long read(long fromOffset, int maxBytes, long upTo, WritableByteChannel out) {
        long end = nextOffset;
        if (fromOffset < 0 || fromOffset > end)
            throw new MqException(ErrorCode.OFFSET_OUT_OF_RANGE, "offset " + fromOffset + " is outside 0.." + end);
        Segment seg = segments.floorEntry(fromOffset).getValue();   // 1. which segment: largest base <= offset
        try {
            return seg.transferTo(fromOffset, maxBytes, upTo, out);  // 2-3. index, scan, send
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public long endOffset() {
        return nextOffset;
    }

    public List<SegmentInfo> segments() {
        List<SegmentInfo> out = new ArrayList<>();
        for (Segment s : segments.values())
            out.add(new SegmentInfo(s.file().getFileName().toString(), s.baseOffset, s.sizeInBytes(), s.indexEntries()));
        return out;
    }

    @Override
    public synchronized void close() throws IOException {
        for (Segment s : segments.values()) s.close();
    }
}
