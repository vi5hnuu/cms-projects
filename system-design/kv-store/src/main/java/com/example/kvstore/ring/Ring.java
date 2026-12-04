package com.example.kvstore.ring;

import com.example.kvstore.model.Hashing;
import com.example.kvstore.model.NodeInfo;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Set;
import java.util.TreeMap;

/**
 * Consistent-hash ring with virtual nodes: every node owns {@code vnodes} token positions, and a key belongs
 * to the nodes found walking clockwise from the key's own token.
 */
public final class Ring {

    private final NavigableMap<Long, NodeInfo> tokens = new TreeMap<>();
    private final List<NodeInfo> nodes;

    public Ring(List<NodeInfo> nodes, int vnodes) {
        this.nodes = List.copyOf(nodes);
        for (NodeInfo node : nodes) {
            for (int i = 0; i < vnodes; i++) {
                // Random-looking but reproducible positions; every node computes the same ring.
                tokens.put(Hashing.hash64(node.id() + "#" + i), node);
            }
        }
    }

    public List<NodeInfo> nodes() {
        return nodes;
    }

    /** Every distinct node in clockwise order from the key's position. */
    public List<NodeInfo> walk(String key) {
        long t = Hashing.token(key);
        Set<NodeInfo> seen = new LinkedHashSet<>();
        for (NodeInfo n : tokens.tailMap(t, true).values()) {
            seen.add(n);
        }
        for (NodeInfo n : tokens.headMap(t, false).values()) {
            seen.add(n);
        }
        return new ArrayList<>(seen);
    }

    /**
     * The key's n home replicas, zone-aware: walking clockwise, take the first node of each zone not yet
     * represented, so n = 3 over three zones gives one replica per zone. If there are fewer zones than n,
     * the remaining places go to the next nodes on the walk.
     */
    public List<NodeInfo> preferenceList(String key, int n) {
        List<NodeInfo> walk = walk(key);
        List<NodeInfo> picked = new ArrayList<>();
        Set<String> zones = new HashSet<>();
        for (NodeInfo node : walk) {
            if (picked.size() < n && zones.add(node.zone())) {
                picked.add(node);
            }
        }
        for (NodeInfo node : walk) {
            if (picked.size() < n && !picked.contains(node)) {
                picked.add(node);
            }
        }
        return picked;
    }

    /** Share of the hash space owned (as first token clockwise) by each node: used to show vnode balance. */
    public Map<String, Double> ownership() {
        Map<String, Double> share = new TreeMap<>();
        Long previous = tokens.lastKey();
        for (Map.Entry<Long, NodeInfo> e : tokens.entrySet()) {
            // Unsigned distance from the previous token, wrapping around the ring.
            double width = unsigned(e.getKey() - previous);
            share.merge(e.getValue().id(), width / Math.pow(2, 64), Double::sum);
            previous = e.getKey();
        }
        return share;
    }

    private static double unsigned(long v) {
        return v >= 0 ? v : v + Math.pow(2, 64);
    }
}
