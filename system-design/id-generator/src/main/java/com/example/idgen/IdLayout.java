package com.example.idgen;

import java.time.Instant;

/**
 * The 64-bit layout: 1 sign bit (always 0) | 41 bits of milliseconds since 2026-01-01 UTC
 * | 3 bits region | 7 bits node | 12 bits sequence. Region and node together are the 10-bit worker.
 */
public final class IdLayout {
    public static final long EPOCH_MS = Instant.parse("2026-01-01T00:00:00Z").toEpochMilli();
    public static final int MAX_SEQ = 4095;          // 12 bits: 4,096 IDs per millisecond per node
    public static final int NODES_PER_REGION = 128;  // 7 bits

    private IdLayout() {}

    /** The 10-bit worker field: region code in the top 3 bits, node number in the low 7. */
    public static int worker(int region, int node) {
        return (region << 7) | node;
    }

    /** Pure arithmetic on the bits: any node (or a command-line tool) can decode any ID. */
    public static Decoded decode(long id) {
        if (id < 0) throw new IllegalArgumentException("IDs are positive");
        long ms = id >>> 22;
        return new Decoded(Long.toString(id), Instant.ofEpochMilli(EPOCH_MS + ms).toString(),
                (int) (id >>> 19) & 0b111, (int) (id >>> 12) & 0b111_1111, (int) id & MAX_SEQ);
    }

    public record Decoded(String id, String time, int region, int node, int sequence) {}
}
