package com.example.collab;

import java.util.List;

/** One edit inside a CRDT update. */
public sealed interface Op {
    /**
     * Characters typed in one run: the first gets {@code id} and goes after {@code after} (null = at the start);
     * character i gets (id.counter + i, id.client) and goes after character i - 1, so a run is a chain.
     */
    record Insert(CharId id, CharId after, String text) implements Op {}

    /** Hide these characters. They stay as tombstones so later inserts can still point at them. */
    record Delete(List<CharId> ids) implements Op {}
}
