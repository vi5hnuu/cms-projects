package com.example.mq;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.Map;

/**
 * Per producer ID: its epoch, last sequence number and its last five batches with their offsets.
 * That is enough to answer a retry with the original offset and to refuse a gap. The window matches the
 * producer's limit of five requests in flight: a retry can't arrive after more than four newer batches.
 */
class ProducerStateTable {
    static final int WINDOW = 5;

    private record Entry(int baseSequence, int lastSequence, long offset) {}

    private static final class State {
        short epoch;
        int lastSequence = -1;
        final Deque<Entry> recent = new ArrayDeque<>();
    }

    private final Map<Long, State> states = new HashMap<>();

    /** Called before offsets are assigned. A new producer ID, or a higher epoch, starts a fresh window at sequence 0. */
    Dedup check(long producerId, short producerEpoch, int baseSequence, int lastSequence) {
        if (producerId < 0) return Dedup.ACCEPT;                   // not an idempotent producer: no checks
        State st = states.get(producerId);
        if (st == null || producerEpoch > st.epoch) {
            if (baseSequence != 0)
                return Dedup.reject(ErrorCode.OUT_OF_ORDER_SEQUENCE, "a new producer or epoch starts at sequence 0, got " + baseSequence);
            st = new State();
            st.epoch = producerEpoch;
            states.put(producerId, st);
            return Dedup.ACCEPT;
        }
        if (producerEpoch < st.epoch)
            return Dedup.reject(ErrorCode.INVALID_PRODUCER_EPOCH, "epoch " + producerEpoch + " was replaced by " + st.epoch);
        for (Entry e : st.recent)                                    // a retry of a batch we already stored?
            if (e.baseSequence == baseSequence && e.lastSequence == lastSequence) return Dedup.duplicate(e.offset);
        if (baseSequence != st.lastSequence + 1)
            return Dedup.reject(ErrorCode.OUT_OF_ORDER_SEQUENCE, "expected sequence " + (st.lastSequence + 1) + ", got " + baseSequence);
        return Dedup.ACCEPT;
    }

    /** Called after the append, with the offset the batch got. */
    void record(long producerId, int baseSequence, int lastSequence, long offset) {
        State st = states.get(producerId);
        if (st == null) return;                                      // not idempotent
        st.lastSequence = lastSequence;
        st.recent.addLast(new Entry(baseSequence, lastSequence, offset));
        if (st.recent.size() > WINDOW) st.recent.removeFirst();
    }

    /** Rebuilding the table from the log at start-up, and on followers, which copy the leader's batches. */
    void replay(RecordBatch batch) {
        if (batch.producerId() < 0) return;
        State st = states.get(batch.producerId());
        if (st == null || batch.producerEpoch() > st.epoch) {
            st = new State();
            st.epoch = batch.producerEpoch();
            states.put(batch.producerId(), st);
        }
        record(batch.producerId(), batch.baseSequence(), batch.lastSequence(), batch.baseOffset());
    }
}
