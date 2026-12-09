package com.example.exchange;

import java.util.ArrayList;
import java.util.List;

/**
 * A reader of one partition's output stream, such as a gateway. It remembers the highest term and the
 * last output sequence number it accepted, drops records from an older term (a deposed leader) and
 * repeats, and counts gaps. A new leader resumes from {@link #nextOutSeq()}.
 */
public final class OutputReader {
    private final List<Event> received = new ArrayList<>();
    private long term, lastOutSeq;
    private int staleDropped, duplicates, gaps;

    public synchronized void onOutput(Event e, long fromTerm) {
        if (fromTerm < term) {                    // fenced: a leader that lost its job
            staleDropped++;
            return;
        }
        term = fromTerm;
        if (e.outSeq() <= lastOutSeq) {
            duplicates++;
            return;
        }
        if (e.outSeq() != lastOutSeq + 1) gaps++;
        received.add(e);
        lastOutSeq = e.outSeq();
    }

    public synchronized List<Event> received() {
        return List.copyOf(received);
    }

    public synchronized long nextOutSeq() {
        return lastOutSeq + 1;
    }

    public synchronized int staleDropped() {
        return staleDropped;
    }

    public synchronized int duplicates() {
        return duplicates;
    }

    public synchronized int gaps() {
        return gaps;
    }
}
