package com.example.mq;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

final class Batches {
    private Batches() {}

    /** A batch of count records from producer pid (epoch 0), starting at sequence baseSequence. */
    static RecordBatch of(long pid, int baseSequence, int count) {
        return of(pid, (short) 0, baseSequence, count, 20);
    }

    static RecordBatch of(long pid, short epoch, int baseSequence, int count, int valueBytes) {
        List<byte[]> values = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            String v = "record-" + (baseSequence + i) + "-";
            values.add((v + "x".repeat(Math.max(0, valueBytes - v.length()))).getBytes(StandardCharsets.UTF_8));
        }
        return RecordBatch.of(pid, epoch, baseSequence, 0L, values);
    }
}
