package com.example.exchange.feed;

import java.util.Comparator;
import java.util.PriorityQueue;

/**
 * A member's feed handler for one channel, fed by both lines (A and B). It keeps the first copy of each
 * sequence number, never applies a message past a gap, asks the retransmission server for small gaps
 * and rebuilds its book from a snapshot when it is too far behind.
 */
public final class FeedHandler {
    public static final long MAX_RETRANSMIT = 500;     // bigger gaps: recover from a snapshot instead

    /** Asks the retransmission server for {@code from..to}; the answer arrives later through {@link #onPacket}. */
    public interface Retransmission { void request(long from, long to); }

    /** Loads a snapshot into {@code book} and returns the last sequence number it includes. */
    public interface Snapshots { long recover(MarketBook book); }

    private final MarketBook book = new MarketBook();
    private final PriorityQueue<FeedPacket> pending = new PriorityQueue<>(Comparator.comparingLong(FeedPacket::firstSequence));
    private final Retransmission retransmit;
    private final Snapshots snapshots;
    private long expected = 1;          // the next sequence number to apply
    private long requestedUpTo;         // gaps up to here are already asked for
    private int requests, recoveries;

    public FeedHandler(Retransmission retransmit, Snapshots snapshots) {
        this.retransmit = retransmit;
        this.snapshots = snapshots;
    }

    public void onPacket(FeedPacket p) {
        if (p.lastSequence() < expected) return;                    // a copy from the other line
        if (p.firstSequence() > expected) {                         // both lines lost something
            pending.add(p);
            long missing = p.firstSequence() - expected;
            if (missing > MAX_RETRANSMIT) {                         // too far behind: start from a snapshot
                expected = snapshots.recover(book) + 1;
                recoveries++;
                drainPending();
            } else if (p.firstSequence() - 1 > requestedUpTo) {     // ask once for each missing range
                retransmit.request(Math.max(expected, requestedUpTo + 1), p.firstSequence() - 1);
                requestedUpTo = p.firstSequence() - 1;
                requests++;
            }
            return;
        }
        p.messagesFrom(expected).forEach(book::apply);
        expected = p.lastSequence() + 1;
        drainPending();                                             // buffered packets that now follow on
    }

    /** Applies buffered packets that now follow on, skipping what was already applied. */
    private void drainPending() {
        while (!pending.isEmpty() && pending.peek().firstSequence() <= expected) {
            FeedPacket q = pending.poll();
            if (q.lastSequence() < expected) continue;
            q.messagesFrom(expected).forEach(book::apply);
            expected = q.lastSequence() + 1;
        }
    }

    public MarketBook book() {
        return book;
    }

    public long expected() {
        return expected;
    }

    public int requests() {
        return requests;
    }

    public int recoveries() {
        return recoveries;
    }

    public int buffered() {
        return pending.size();
    }
}
