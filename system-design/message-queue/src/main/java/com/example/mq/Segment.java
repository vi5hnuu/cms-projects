package com.example.mq;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.WritableByteChannel;
import java.nio.file.Path;
import java.util.function.Consumer;

import static java.nio.file.StandardOpenOption.CREATE;
import static java.nio.file.StandardOpenOption.READ;
import static java.nio.file.StandardOpenOption.WRITE;

/**
 * One segment: a .log file named after its first offset, holding record batches exactly as they arrived,
 * plus its sparse index. Appends go to the page cache; there is no fsync (durability comes from replicas).
 */
class Segment implements AutoCloseable {
    final long baseOffset;
    private final Path file;
    private final FileChannel channel;
    private final OffsetIndex index = new OffsetIndex();
    private volatile int size;                    // bytes of complete batches; readers never look past it
    private int bytesSinceLastEntry;
    private long nextOffset;

    private Segment(long baseOffset, Path file, FileChannel channel) {
        this.baseOffset = baseOffset;
        this.file = file;
        this.channel = channel;
        this.nextOffset = baseOffset;
    }

    static Path fileName(Path dir, long baseOffset) {
        return dir.resolve("%020d.log".formatted(baseOffset));   // zero-padded: a listing sorts by offset
    }

    static Segment create(Path dir, long baseOffset) throws IOException {
        Path file = fileName(dir, baseOffset);
        return new Segment(baseOffset, file, FileChannel.open(file, CREATE, READ, WRITE));
    }

    /**
     * Opens an existing segment after a restart: reads every batch, checks its CRC, rebuilds the index and
     * cuts the file at the first torn or corrupt batch. Returns true if it had to cut.
     */
    boolean recover(Consumer<RecordBatch> eachBatch) throws IOException {
        long fileSize = channel.size();
        int pos = 0;
        while (pos + RecordBatch.HEADER_SIZE <= fileSize) {
            int batchSize = RecordBatch.LOG_OVERHEAD + readHeader(pos).getInt(RecordBatch.LENGTH_OFFSET);
            if (batchSize < RecordBatch.HEADER_SIZE || pos + (long) batchSize > fileSize) break;   // torn tail
            ByteBuffer bytes = ByteBuffer.allocate(batchSize);
            readFully(bytes, pos);
            RecordBatch batch = RecordBatch.readFrom(bytes.flip());
            if (!batch.isValid()) break;                                                  // corrupt: CRC mismatch
            indexAndCount(batch, pos);
            eachBatch.accept(batch);
            pos += batchSize;
            size = pos;
        }
        boolean cut = pos < fileSize;
        if (cut) channel.truncate(pos);
        return cut;
    }

    void append(RecordBatch batch) {
        int pos = size;
        indexAndCount(batch, pos);
        ByteBuffer bytes = batch.buffer();
        long at = pos;
        try {
            while (bytes.hasRemaining()) at += channel.write(bytes, at);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        size = pos + batch.sizeInBytes();             // publish only after the whole batch is written
    }

    private void indexAndCount(RecordBatch batch, int position) {
        if (index.entries() == 0 || bytesSinceLastEntry >= OffsetIndex.INTERVAL) {
            index.add((int) (batch.baseOffset() - baseOffset), position);   // sparse: one entry per 4 KiB
            bytesSinceLastEntry = 0;
        }
        bytesSinceLastEntry += batch.sizeInBytes();
        nextOffset = batch.lastOffset() + 1;
    }

    /**
     * Sends whole batches from the one containing fromOffset, stopping before the first batch that reaches
     * highWatermark (for a follower's fetch the leader passes its log end offset instead) or would exceed
     * maxBytes; at least one batch is sent if any is below the limit, so a large batch can't stall a reader.
     */
    long transferTo(long fromOffset, int maxBytes, long highWatermark, WritableByteChannel socket)
            throws IOException {
        int start = index.floorPosition(fromOffset - baseOffset);       // binary search in the sparse index
        int pos = scanToBatchContaining(fromOffset, start);             // skip 61-byte batch headers
        int end = endOfBatchesBelow(highWatermark, pos, maxBytes);      // never past the high watermark
        long sent = 0;                                                  // sendfile on Linux (plaintext only);
        while (pos + sent < end)                                        // a socket may take only part per call
            sent += channel.transferTo(pos + sent, end - pos - sent, socket);
        return sent;
    }

    /** Reads only batch headers, from an index position, until the batch whose last offset is >= fromOffset. */
    int scanToBatchContaining(long fromOffset, int start) throws IOException {
        int pos = start;
        int limit = size;
        while (pos < limit) {
            ByteBuffer h = readHeader(pos);
            if (lastOffsetOf(h) >= fromOffset) return pos;
            pos += RecordBatch.LOG_OVERHEAD + h.getInt(RecordBatch.LENGTH_OFFSET);
        }
        return limit;                                                    // fromOffset is past this segment's end
    }

    int endOfBatchesBelow(long highWatermark, int pos, int maxBytes) throws IOException {
        int end = pos;
        int limit = size;
        while (end < limit) {
            ByteBuffer h = readHeader(end);
            if (lastOffsetOf(h) >= highWatermark) break;
            int batchSize = RecordBatch.LOG_OVERHEAD + h.getInt(RecordBatch.LENGTH_OFFSET);
            if (end > pos && end + batchSize - pos > maxBytes) break;
            end += batchSize;
        }
        return end;
    }

    private static long lastOffsetOf(ByteBuffer header) {
        return header.getLong(0) + header.getInt(23);                    // baseOffset + lastOffsetDelta
    }

    private ByteBuffer readHeader(int pos) throws IOException {
        ByteBuffer h = ByteBuffer.allocate(RecordBatch.HEADER_SIZE);
        readFully(h, pos);
        return h;
    }

    private void readFully(ByteBuffer dst, long pos) throws IOException {
        while (dst.hasRemaining()) {
            if (channel.read(dst, pos + dst.position()) < 0) throw new IOException("unexpected end of " + file);
        }
    }

    int sizeInBytes()   { return size; }
    long nextOffset()   { return nextOffset; }
    int indexEntries()  { return index.entries(); }
    Path file()         { return file; }

    @Override
    public void close() throws IOException {
        channel.close();
    }
}
