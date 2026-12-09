package com.example.collab;

/**
 * A character's identity: a Lamport counter plus the CRDT client ID that created it. IDs are compared
 * counter first, then client ID, which is the tie rule for concurrent inserts at the same place.
 */
public record CharId(long counter, String client) implements Comparable<CharId> {
    @Override
    public int compareTo(CharId o) {
        int c = Long.compare(counter, o.counter);
        return c != 0 ? c : client.compareTo(o.client);
    }

    CharId next(int i) {
        return new CharId(counter + i, client);
    }
}
