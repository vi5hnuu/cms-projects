package com.example.objectstore;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.zip.CRC32C;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/** Bytes in and out of the data nodes: cut into segments, erasure-code each one, read back from any k chunks. */
@Component
public class DataPath {
    private static final Logger log = LoggerFactory.getLogger(DataPath.class);

    private final ReedSolomon codec;
    private final DataNodes nodes;
    private final StoreConfig config;

    public DataPath(ReedSolomon codec, DataNodes nodes, StoreConfig config) {
        this.codec = codec;
        this.nodes = nodes;
        this.config = config;
    }

    /** Streams the body segment by segment, so a large object never has to fit in memory. */
    public StoredBytes write(ObjectId id, InputStream body) {
        int segmentSize = (int) config.segmentSize().toBytes();
        CRC32C crc = new CRC32C();
        MessageDigest md5 = md5();
        long size = 0;
        try {
            for (int seq = 0; ; seq++) {
                byte[] segment = body.readNBytes(segmentSize);
                if (segment.length == 0) break;
                crc.update(segment);
                md5.update(segment);
                writeSegment(id, seq, segment);
                size += segment.length;
                if (segment.length < segmentSize) break;
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        String crc32c = Base64.getEncoder().encodeToString(ByteBuffer.allocate(4).putInt((int) crc.getValue()).array());
        return new StoredBytes(size, segmentSize, crc32c, HexFormat.of().formatHex(md5.digest()));
    }

    private void writeSegment(ObjectId id, int seq, byte[] segment) {
        byte[][] chunks = codec.encode(segment);                                  // k data chunks unchanged + m parity
        List<CompletableFuture<Boolean>> writes = nodes.write(id, seq, chunks);   // chunk i to node i, in parallel
        Acks acks = Acks.await(writes, config.writeDeadline());                   // wait for all, but only until the deadline
        if (acks.durable() < codec.k() + config.ackMargin()) {
            throw new NotEnoughNodesException("segment " + seq + ": " + acks.durable() + " chunks durable");   // 503
        }
        if (!acks.missing().isEmpty()) {                                          // production queues these for repair
            log.warn("object {} segment {} stored without chunks {}", id, seq, acks.missing());
        }
    }

    /** Reads the k data chunks; only if some are missing or corrupt does it fetch parity and decode. */
    public byte[] readSegment(ObjectVersion v, int seq) {
        int length = v.segmentLength(seq);
        int chunkLength = codec.chunkLength(length);
        int k = codec.k();
        byte[][] chunks = new byte[k + codec.m()][];
        fetch(v.objectId(), seq, 0, k, chunkLength, chunks);
        int alive = count(chunks);
        if (alive < k) {
            fetch(v.objectId(), seq, k, k + codec.m(), chunkLength, chunks);
            alive = count(chunks);
        }
        if (alive < k) {
            throw new NotEnoughNodesException("segment " + seq + ": only " + alive + " of " + chunks.length + " chunks readable");
        }
        byte[][] data = codec.decodeData(chunks);
        byte[] segment = new byte[length];
        for (int i = 0; i < k; i++) {
            int from = i * chunkLength;
            if (from < length) System.arraycopy(data[i], 0, segment, from, Math.min(chunkLength, length - from));
        }
        return segment;
    }

    private void fetch(ObjectId id, int seq, int from, int to, int chunkLength, byte[][] into) {
        CompletableFuture<?>[] reads = new CompletableFuture<?>[to - from];
        for (int i = from; i < to; i++) {
            int index = i;
            reads[i - from] = nodes.read(id, seq, index).thenAccept(b -> into[index] = b != null && b.length == chunkLength ? b : null);
        }
        CompletableFuture.allOf(reads).join();
    }

    private static int count(byte[][] chunks) {
        int n = 0;
        for (byte[] c : chunks) if (c != null) n++;
        return n;
    }

    private static MessageDigest md5() {
        try {
            return MessageDigest.getInstance("MD5");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
