package com.example.mq;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.CRC32C;

/**
 * The unit the partition stores and moves: a 61-byte header with Kafka's v2 field layout, then the records.
 *
 * <pre>
 *  0 baseOffset      int64  set by the leader on append  ┐ not covered
 *  8 batchLength     int32  bytes after this field        │ by the CRC
 * 12 leaderEpoch     int32  set by the leader on append  ┘
 * 16 magic           int8   2
 * 17 crc             int32  CRC32C of bytes 21..end
 * 21 attributes      int16  0 (no compression in this project)
 * 23 lastOffsetDelta int32  recordCount - 1
 * 27 baseTimestamp   int64
 * 35 maxTimestamp    int64
 * 43 producerId      int64  -1 = not idempotent
 * 51 producerEpoch   int16
 * 53 baseSequence    int32
 * 57 recordCount     int32
 * 61 records: each is an int32 length and the value bytes (simplified; no keys, headers or varints)
 * </pre>
 *
 * The producer builds the batch and its CRC; the leader only fills in base offset and epoch, which
 * the CRC doesn't cover, so the stored bytes are the bytes that arrived.
 */
public final class RecordBatch {
    public static final int HEADER_SIZE = 61;
    static final int LENGTH_OFFSET = 8;
    static final int LOG_OVERHEAD = 12;                 // baseOffset + batchLength
    private static final int EPOCH_OFFSET = 12;
    private static final int CRC_OFFSET = 17;
    private static final int ATTRIBUTES_OFFSET = 21;
    private static final int LAST_OFFSET_DELTA_OFFSET = 23;
    private static final int PRODUCER_ID_OFFSET = 43;
    private static final int PRODUCER_EPOCH_OFFSET = 51;
    private static final int BASE_SEQUENCE_OFFSET = 53;
    private static final int RECORD_COUNT_OFFSET = 57;

    private final ByteBuffer buffer;                     // exactly one batch, position 0

    private RecordBatch(ByteBuffer buffer) {
        this.buffer = buffer;
    }

    /** What a producer does: one batch of values with its producer ID, epoch and first sequence number. */
    public static RecordBatch of(long producerId, short producerEpoch, int baseSequence, long timestampMs, List<byte[]> values) {
        if (values.isEmpty()) throw new IllegalArgumentException("a batch needs at least one record");
        int size = HEADER_SIZE + values.stream().mapToInt(v -> 4 + v.length).sum();
        ByteBuffer b = ByteBuffer.allocate(size);
        b.putLong(0).putInt(size - LOG_OVERHEAD).putInt(-1).put((byte) 2).putInt(0)
         .putShort((short) 0).putInt(values.size() - 1).putLong(timestampMs).putLong(timestampMs)
         .putLong(producerId).putShort(producerEpoch).putInt(baseSequence).putInt(values.size());
        for (byte[] v : values) b.putInt(v.length).put(v);
        b.putInt(CRC_OFFSET, (int) crcOf(b));
        return new RecordBatch(b.clear());
    }

    /** Wraps the batch at the buffer's position (whose header must be complete) and advances past it. */
    static RecordBatch readFrom(ByteBuffer src) {
        if (src.remaining() < HEADER_SIZE) throw new MqException(ErrorCode.CORRUPT_MESSAGE, "truncated batch header");
        int size = LOG_OVERHEAD + src.getInt(src.position() + LENGTH_OFFSET);
        if (size < HEADER_SIZE || size > src.remaining()) throw new MqException(ErrorCode.CORRUPT_MESSAGE, "bad batch length");
        ByteBuffer one = src.slice(src.position(), size);
        src.position(src.position() + size);
        return new RecordBatch(one);
    }

    /** All batches in a fetch response, in order. */
    static List<RecordBatch> readAll(ByteBuffer src) {
        List<RecordBatch> batches = new ArrayList<>();
        while (src.hasRemaining()) batches.add(readFrom(src));
        return batches;
    }

    private static long crcOf(ByteBuffer b) {
        CRC32C crc = new CRC32C();
        crc.update(b.slice(ATTRIBUTES_OFFSET, b.capacity() - ATTRIBUTES_OFFSET));
        return crc.getValue();
    }

    boolean isValid() {
        return buffer.get(16) == 2 && (int) crcOf(buffer) == buffer.getInt(CRC_OFFSET);
    }

    /** The leader's only change to the producer's bytes: both fields sit outside the CRC. */
    void setBaseOffsetAndEpoch(long baseOffset, int leaderEpoch) {
        buffer.putLong(0, baseOffset).putInt(EPOCH_OFFSET, leaderEpoch);
    }

    public long baseOffset()    { return buffer.getLong(0); }
    public long lastOffset()    { return baseOffset() + buffer.getInt(LAST_OFFSET_DELTA_OFFSET); }
    public int leaderEpoch()    { return buffer.getInt(EPOCH_OFFSET); }
    public long producerId()    { return buffer.getLong(PRODUCER_ID_OFFSET); }
    public short producerEpoch() { return buffer.getShort(PRODUCER_EPOCH_OFFSET); }
    public int baseSequence()   { return buffer.getInt(BASE_SEQUENCE_OFFSET); }
    public int lastSequence()   { return baseSequence() + recordCount() - 1; }
    public int recordCount()    { return buffer.getInt(RECORD_COUNT_OFFSET); }
    public int sizeInBytes()    { return buffer.capacity(); }

    /** A read-only view of the whole batch, ready to write. */
    ByteBuffer buffer() {
        return buffer.asReadOnlyBuffer().clear();
    }

    /** What a consumer's client library does: unpack the values (the broker never needs to). */
    public List<byte[]> values() {
        ByteBuffer b = buffer().position(HEADER_SIZE);
        List<byte[]> values = new ArrayList<>(recordCount());
        for (int i = 0; i < recordCount(); i++) {
            byte[] v = new byte[b.getInt()];
            b.get(v);
            values.add(v);
        }
        return values;
    }
}
