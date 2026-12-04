package com.example.kvstore.cluster;

/**
 * A node's heartbeat as gossiped: the generation is the node's start time, so a restarted node's
 * counter starting again at 1 still counts as newer than anything from its previous life.
 */
public record Heartbeat(long generation, long version) implements Comparable<Heartbeat> {

    @Override
    public int compareTo(Heartbeat o) {
        int c = Long.compare(generation, o.generation);
        return c != 0 ? c : Long.compare(version, o.version);
    }
}
