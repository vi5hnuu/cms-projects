package com.example.mq;

import java.util.Arrays;

/**
 * A segment's sparse offset index: one entry (offset relative to the segment's base, byte position)
 * per INTERVAL bytes of log, 8 bytes each. Kept in memory and rebuilt from the .log at start-up;
 * Kafka also writes it to a .index file next to the segment.
 */
class OffsetIndex {
    static final int INTERVAL = 4096;            // Kafka's index.interval.bytes default

    private int[] relOffsets = new int[64];
    private int[] positions = new int[64];
    private int entries;

    synchronized void add(int relOffset, int position) {
        if (entries == relOffsets.length) {
            relOffsets = Arrays.copyOf(relOffsets, entries * 2);
            positions = Arrays.copyOf(positions, entries * 2);
        }
        relOffsets[entries] = relOffset;
        positions[entries] = position;
        entries++;
    }

    /** Byte position of the last entry at or before relOffset (binary search); 0 if there is none. */
    synchronized int floorPosition(long relOffset) {
        int lo = 0, hi = entries - 1, found = -1;
        while (lo <= hi) {
            int mid = (lo + hi) >>> 1;
            if (relOffsets[mid] <= relOffset) { found = mid; lo = mid + 1; } else hi = mid - 1;
        }
        return found < 0 ? 0 : positions[found];
    }

    synchronized int entries() {
        return entries;
    }
}
