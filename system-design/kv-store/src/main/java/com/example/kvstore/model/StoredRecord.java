package com.example.kvstore.model;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Everything one replica holds for one key: the siblings (one in last-write-wins mode, possibly several in
 * version-vector mode) and the version vector summarising every write those siblings reflect.
 */
public record StoredRecord(List<Sibling> siblings, VersionVector context) {

    /**
     * Last write wins: highest timestamp. Ties are broken the same way on every replica: a deletion wins
     * (as in Cassandra), then the higher coordinator id, then the higher value.
     */
    static final Comparator<Sibling> LWW_ORDER = Comparator.comparingLong(Sibling::timestamp)
            .thenComparing(Sibling::tombstone)
            .thenComparing(Sibling::writer)
            .thenComparing(Sibling::value, Comparator.nullsFirst(Comparator.naturalOrder()));

    private static final Comparator<Sibling> CANONICAL = Comparator
            .comparing(Sibling::dot, Comparator.nullsFirst(Comparator.naturalOrder()))
            .thenComparing(LWW_ORDER);

    public StoredRecord {
        siblings = siblings.stream().sorted(CANONICAL).toList();
        context = context == null ? VersionVector.EMPTY : context;
    }

    /**
     * Combines two replicas' copies; the result is the same in any order (commutative, associative,
     * idempotent), which is what lets hints, read repair and anti-entropy apply it in any order.
     */
    public static StoredRecord merge(StoredRecord a, StoredRecord b) {
        if (a == null) {
            return b;
        }
        if (b == null) {
            return a;
        }
        boolean dotted = a.siblings.stream().anyMatch(s -> s.dot() != null) || b.siblings.stream().anyMatch(s -> s.dot() != null);
        if (!dotted) {
            List<Sibling> all = new ArrayList<>(a.siblings);
            all.addAll(b.siblings);
            return new StoredRecord(all.stream().max(LWW_ORDER).map(List::of).orElse(List.of()), VersionVector.EMPTY);
        }
        // Dotted version vectors: keep a sibling if the other side also has it, or hasn't seen its write yet.
        // A sibling one side has dropped while the other side's context covers its dot was replaced: drop it.
        List<Sibling> kept = new ArrayList<>();
        for (Sibling s : a.siblings) {
            if (b.siblings.contains(s) || !b.context.covers(s.dot())) {
                kept.add(s);
            }
        }
        for (Sibling s : b.siblings) {
            if (!a.siblings.contains(s) && !a.context.covers(s.dot())) {
                kept.add(s);
            }
        }
        return new StoredRecord(kept, a.context.merge(b.context));
    }

    /** Values a read returns (deleted and expired versions count as absent). */
    public List<String> liveValues(long now) {
        return siblings.stream().filter(s -> s.liveAt(now)).map(Sibling::value).toList();
    }

    /** Drops versions past their purge time; null when nothing worth keeping is left. */
    public StoredRecord withoutPurgeable(long now, long graceMillis) {
        List<Sibling> kept = siblings.stream().filter(s -> !s.purgeableAt(now, graceMillis)).toList();
        if (kept.size() == siblings.size()) {
            return this;
        }
        // The context stays: a home replica needs its own counter to keep minting new dots.
        return kept.isEmpty() && context.counters().isEmpty() ? null : new StoredRecord(kept, context);
    }

    /** Hash of the whole record: what a digest read and the Merkle-tree leaves compare. */
    public static long digest(StoredRecord r) {
        if (r == null) {
            return 0L;
        }
        StringBuilder sb = new StringBuilder();
        for (Sibling s : r.siblings) {
            sb.append(s.dot()).append('|').append(s.timestamp()).append('|').append(s.writer()).append('|')
                    .append(s.expiresAt()).append('|').append(s.value() == null ? "\u0000" : s.value()).append('\n');
        }
        sb.append(r.context);
        return Hashing.hash64(sb.toString().getBytes(StandardCharsets.UTF_8));
    }
}
