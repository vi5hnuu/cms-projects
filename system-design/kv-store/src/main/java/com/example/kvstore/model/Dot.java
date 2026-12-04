package com.example.kvstore.model;

/** The n-th write coordinated by one home replica: the identity of one sibling. */
public record Dot(String node, long counter) implements Comparable<Dot> {

    @Override
    public int compareTo(Dot o) {
        int c = node.compareTo(o.node);
        return c != 0 ? c : Long.compare(counter, o.counter);
    }

    @Override
    public String toString() {
        return node + ":" + counter;
    }
}
