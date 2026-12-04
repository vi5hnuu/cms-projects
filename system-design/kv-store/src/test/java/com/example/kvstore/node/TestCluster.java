package com.example.kvstore.node;

import com.example.kvstore.model.NodeInfo;

import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;

/**
 * Six real nodes in one JVM (zones a, b, c with two nodes each), each with its own log files, joined by an
 * {@link InMemoryNetwork}. Time only moves when a test advances the clock, and gossip only runs when a test
 * calls {@link #gossipRound()}, so every run takes the same steps.
 */
final class TestCluster implements AutoCloseable {

    static final List<NodeInfo> NODES = List.of(
            new NodeInfo("n1", "zone-a", "mem://n1"), new NodeInfo("n2", "zone-a", "mem://n2"),
            new NodeInfo("n3", "zone-b", "mem://n3"), new NodeInfo("n4", "zone-b", "mem://n4"),
            new NodeInfo("n5", "zone-c", "mem://n5"), new NodeInfo("n6", "zone-c", "mem://n6"));

    final MutableClock clock = new MutableClock(1_800_000_000_000L);
    final InMemoryNetwork network = new InMemoryNetwork();
    private final Path dir;

    TestCluster(Path dir) {
        this.dir = dir;
        for (NodeInfo n : NODES) {
            boot(n.id());
        }
        gossipFor(10);   // everyone hears from everyone before the test starts
    }

    KvNode node(String id) {
        return network.nodes.get(id);
    }

    NodeInfo info(String id) {
        return NODES.stream().filter(n -> n.id().equals(id)).findFirst().orElseThrow();
    }

    List<KvNode> running() {
        List<KvNode> out = new ArrayList<>();
        for (NodeInfo n : NODES) {
            if (network.nodes.containsKey(n.id())) {
                out.add(network.nodes.get(n.id()));
            }
        }
        return out;
    }

    /** The process dies: connections are refused and its files are closed. */
    void stop(String id) {
        network.stop(id);
        network.nodes.remove(id).close();
    }

    /** A new process starts on the same data directory: it recovers its log and gossips a new generation. */
    void restart(String id) {
        boot(id);
        network.start(id);
    }

    private void boot(String id) {
        NodeSettings s = NodeSettings.defaults(id, dir.resolve(id));
        network.nodes.put(id, new KvNode(s, NODES, network.transportFor(id), clock));
    }

    /** One second passes and every running node runs one gossip round. */
    void gossipRound() {
        clock.advance(Duration.ofSeconds(1));
        for (KvNode n : running()) {
            n.gossip().round();
        }
    }

    void gossipFor(int rounds) {
        for (int i = 0; i < rounds; i++) {
            gossipRound();
        }
    }

    /** Gossips until the condition holds; returns the number of rounds it took. */
    int gossipUntil(BooleanSupplier condition, int maxRounds) {
        for (int i = 0; i <= maxRounds; i++) {
            if (condition.getAsBoolean()) {
                return i;
            }
            gossipRound();
        }
        throw new AssertionError("condition not reached after " + maxRounds + " gossip rounds");
    }

    boolean allRunningSee(String id, boolean alive) {
        return running().stream().filter(n -> !n.self().id().equals(id))
                .allMatch(n -> n.membership().isAlive(info(id)) == alive);
    }

    int awaitDown(String id) {
        return gossipUntil(() -> allRunningSee(id, false), 120);
    }

    int awaitUp(String id) {
        return gossipUntil(() -> allRunningSee(id, true), 30);
    }

    int replayAllHints() {
        return running().stream().mapToInt(n -> n.handoff().replay()).sum();
    }

    @Override
    public void close() {
        for (KvNode n : running()) {
            n.close();
        }
        network.close();
    }
}
