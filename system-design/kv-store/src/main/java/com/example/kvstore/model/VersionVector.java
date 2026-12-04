package com.example.kvstore.model;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Collections;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.stream.Collectors;

/**
 * Per key: for each replica, how many of its writes have been seen. It is the causal "context" a client
 * reads and sends back with its next write, so the store knows which siblings that write replaces.
 */
public record VersionVector(SortedMap<String, Long> counters) {

    public static final VersionVector EMPTY = new VersionVector(new TreeMap<>());

    public VersionVector {
        counters = Collections.unmodifiableSortedMap(new TreeMap<>(counters));
    }

    public long get(String node) {
        return counters.getOrDefault(node, 0L);
    }

    /** True if the write named by the dot is already included in this vector. */
    public boolean covers(Dot dot) {
        return get(dot.node()) >= dot.counter();
    }

    public VersionVector merge(VersionVector other) {
        TreeMap<String, Long> m = new TreeMap<>(counters);
        other.counters.forEach((k, v) -> m.merge(k, v, Math::max));
        return new VersionVector(m);
    }

    public VersionVector with(Dot dot) {
        TreeMap<String, Long> m = new TreeMap<>(counters);
        m.merge(dot.node(), dot.counter(), Math::max);
        return new VersionVector(m);
    }

    /** Opaque string handed to clients ("" for an empty context). */
    public String encode() {
        if (counters.isEmpty()) {
            return "";
        }
        String plain = counters.entrySet().stream().map(e -> e.getKey() + ":" + e.getValue()).collect(Collectors.joining(","));
        return Base64.getUrlEncoder().withoutPadding().encodeToString(plain.getBytes(StandardCharsets.UTF_8));
    }

    public static VersionVector decode(String context) {
        if (context == null || context.isBlank()) {
            return EMPTY;
        }
        String plain = new String(Base64.getUrlDecoder().decode(context), StandardCharsets.UTF_8);
        TreeMap<String, Long> m = new TreeMap<>();
        for (String part : plain.split(",")) {
            int i = part.lastIndexOf(':');
            m.put(part.substring(0, i), Long.parseLong(part.substring(i + 1)));
        }
        return new VersionVector(m);
    }

    @Override
    public String toString() {
        return counters.toString();
    }
}
