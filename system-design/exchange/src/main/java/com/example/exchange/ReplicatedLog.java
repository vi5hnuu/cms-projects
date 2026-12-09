package com.example.exchange;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * A partition's input log, copied to three nodes (A = leader, B = hot standby, C = log-only replica),
 * simulated in one process. An input is committed once two of the three copies hold it. A node that is
 * down misses appends and catches up when it comes back. Real systems use Raft (e.g. Aeron Cluster);
 * this keeps only what the failover rules need: copies, a majority commit index, and catch-up.
 */
public final class ReplicatedLog {
    public static final int A = 0, B = 1, C = 2;

    private final List<List<SequencedMessage>> copies = List.of(new ArrayList<>(), new ArrayList<>(), new ArrayList<>());
    private final boolean[] up = {true, true, true};

    public synchronized void append(SequencedMessage s) {
        if (s.sequence() != lastSequence() + 1) {
            throw new IllegalStateException("input " + s.sequence() + " would leave a gap after " + lastSequence());
        }
        for (int node = 0; node < copies.size(); node++) {
            if (up[node]) copies.get(node).add(s);
        }
    }

    /** The highest sequence number held by at least two of the three nodes. */
    public synchronized long commitIndex() {
        long[] held = copies.stream().mapToLong(List::size).sorted().toArray();
        return held[1];                                   // sorted ascending: the middle one is on 2 of 3
    }

    /** The highest sequence number any node holds. */
    public synchronized long lastSequence() {
        return copies.stream().mapToLong(List::size).max().orElse(0);
    }

    public synchronized void setUp(int node, boolean isUp) {
        up[node] = isUp;
        if (isUp) {                                       // catch up from the longest copy
            List<SequencedMessage> longest = copies.stream().max((x, y) -> Integer.compare(x.size(), y.size())).orElseThrow();
            List<SequencedMessage> mine = copies.get(node);
            mine.addAll(longest.subList(mine.size(), longest.size()));
        }
    }

    /** This node's copy, up to the commit index: what a follower may apply. */
    public synchronized List<SequencedMessage> committed(int node) {
        List<SequencedMessage> mine = copies.get(node);
        return List.copyOf(mine.subList(0, (int) Math.min(mine.size(), commitIndex())));
    }

    @Override
    public synchronized String toString() {
        return "ReplicatedLog" + Arrays.toString(copies.stream().mapToInt(List::size).toArray()) + Arrays.toString(up);
    }
}
