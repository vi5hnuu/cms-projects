package com.example.kvstore.cluster;

import com.example.kvstore.model.NodeInfo;
import com.example.kvstore.ring.Ring;

import java.time.Clock;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import java.util.Set;
import java.util.TreeMap;

/**
 * This node's view of the cluster: the latest heartbeat it has heard from every node (spread by gossip) and a
 * phi accrual detector per node. A node judged down is only routed around; it is never removed.
 */
public final class Membership {

    private final NodeInfo self;
    private final Ring ring;
    private final Clock clock;
    private final double phiThreshold;
    private final Random random;
    private final Map<String, Heartbeat> heartbeats = new TreeMap<>();
    private final Map<String, PhiAccrualDetector> detectors = new TreeMap<>();

    public Membership(NodeInfo self, Ring ring, Clock clock, double phiThreshold, long expectedIntervalMillis, Random random) {
        this.self = self;
        this.ring = ring;
        this.clock = clock;
        this.phiThreshold = phiThreshold;
        this.random = random;
        long now = clock.millis();
        heartbeats.put(self.id(), new Heartbeat(now, 0));
        for (NodeInfo n : ring.nodes()) {
            if (!n.equals(self)) {
                detectors.put(n.id(), new PhiAccrualDetector(expectedIntervalMillis, 100, now));
            }
        }
    }

    /** Called once per gossip round: our own heartbeat moves on. */
    public synchronized void beat() {
        Heartbeat h = heartbeats.get(self.id());
        heartbeats.put(self.id(), new Heartbeat(h.generation(), h.version() + 1));
    }

    public synchronized Map<String, Heartbeat> heartbeats() {
        return new TreeMap<>(heartbeats);
    }

    /** Takes in what a peer gossiped; a newer heartbeat for a node counts as an arrival for its detector. */
    public synchronized void merge(Map<String, Heartbeat> incoming) {
        long now = clock.millis();
        incoming.forEach((id, hb) -> {
            if (id.equals(self.id()) || !detectors.containsKey(id)) {
                return;
            }
            Heartbeat known = heartbeats.get(id);
            if (known == null || hb.compareTo(known) > 0) {
                heartbeats.put(id, hb);
                detectors.get(id).heartbeat(now);
            }
        });
    }

    public double phi(String nodeId) {
        if (nodeId.equals(self.id())) {
            return 0;
        }
        return detectors.get(nodeId).phi(clock.millis());
    }

    public boolean isAlive(NodeInfo node) {
        return phi(node.id()) < phiThreshold;
    }

    /** A random other node to gossip with; down nodes are included so that their return is noticed. */
    public synchronized NodeInfo pickGossipPeer() {
        List<NodeInfo> others = ring.nodes().stream().filter(n -> !n.equals(self)).toList();
        return others.get(random.nextInt(others.size()));
    }

    /**
     * Where a write's N copies go (sloppy quorum): each live home replica, and for each home replica judged
     * down, the next live node on the ring that isn't already used, from the same zone if there is one, which
     * keeps the copy for it as a hint.
     */
    public List<Target> healthyTargets(String key, List<NodeInfo> home) {
        List<Target> targets = new ArrayList<>();
        Set<NodeInfo> used = new HashSet<>(home);
        List<NodeInfo> walk = ring.walk(key);
        for (NodeInfo h : home) {
            if (isAlive(h)) {
                targets.add(new Target(h, null));
                continue;
            }
            Optional<NodeInfo> fallback = walk.stream()
                    .filter(c -> !used.contains(c) && isAlive(c) && c.zone().equals(h.zone()))
                    .findFirst()
                    .or(() -> walk.stream().filter(c -> !used.contains(c) && isAlive(c)).findFirst());
            fallback.ifPresent(f -> {
                used.add(f);
                targets.add(new Target(f, h.id()));
            });
        }
        return targets;
    }

    /** Node id to alive/down, as this node sees it. */
    public Map<String, String> view() {
        Map<String, String> v = new TreeMap<>();
        for (NodeInfo n : ring.nodes()) {
            v.put(n.id(), isAlive(n) ? "up" : "down");
        }
        return v;
    }
}
