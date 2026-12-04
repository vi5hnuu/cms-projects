package com.example.kvstore.node;

import com.example.kvstore.cluster.Membership;
import com.example.kvstore.cluster.Transport;
import com.example.kvstore.model.NodeInfo;
import com.example.kvstore.ring.Ring;
import com.example.kvstore.storage.HintStore;
import com.example.kvstore.storage.LogStore;
import com.example.kvstore.storage.ReplicaStore;

import java.time.Clock;
import java.util.List;
import java.util.Random;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Pattern;

/**
 * One node, wired from plain objects: storage engine, hint store, ring, membership, coordinator and the
 * background jobs. Spring creates one per process; the tests create six in one JVM.
 */
public final class KvNode implements AutoCloseable {

    private final NodeInfo self;
    private final Ring ring;
    private final ReplicaStore store;
    private final HintStore hints;
    private final Membership membership;
    private final Coordinator coordinator;
    private final Replica replica;
    private final Gossip gossip;
    private final HintedHandoff handoff;
    private final AntiEntropy antiEntropy;
    private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
    private int nextRepairPeer;

    public KvNode(NodeSettings s, List<NodeInfo> cluster, Transport transport, Clock clock) {
        this.self = cluster.stream().filter(c -> c.id().equals(s.nodeId())).findFirst()
                .orElseThrow(() -> new IllegalArgumentException(s.nodeId() + " is not in the cluster list"));
        this.ring = new Ring(cluster, s.vnodes());
        this.store = new ReplicaStore(new LogStore(s.dataDir().resolve("data.log"), s.syncEveryWrite()), clock, s.tombstoneGrace());
        this.hints = new HintStore(new LogStore(s.dataDir().resolve("hints.log"), s.syncEveryWrite()));
        this.membership = new Membership(self, ring, clock, s.phiThreshold(), s.gossipIntervalMillis(), new Random(s.randomSeed()));
        Peers peers = new Peers(self, transport, executor);
        this.antiEntropy = new AntiEntropy(self, ring, s.replicas(), store, s.merkleDepth(), s.rpcTimeout());
        antiEntropy.bindPeers(peers);
        this.coordinator = new Coordinator(self, ring, s.replicas(), membership, peers, store, clock,
                s.writeTimeout(), s.readTimeout(), Pattern.compile(s.vvKeyPattern()));
        this.replica = new Replica(self, store, hints, membership, antiEntropy, () -> coordinator);
        peers.bindLocal(replica);
        this.gossip = new Gossip(self, membership, peers, s.rpcTimeout());
        this.handoff = new HintedHandoff(ring, hints, membership, peers, s.rpcTimeout());
    }

    public NodeInfo self() {
        return self;
    }

    public Ring ring() {
        return ring;
    }

    public Coordinator coordinator() {
        return coordinator;
    }

    public Replica replica() {
        return replica;
    }

    public ReplicaStore store() {
        return store;
    }

    public Membership membership() {
        return membership;
    }

    public Gossip gossip() {
        return gossip;
    }

    public HintedHandoff handoff() {
        return handoff;
    }

    public AntiEntropy antiEntropy() {
        return antiEntropy;
    }

    /** Repairs with the next other node in turn (called on a schedule); returns null if that node is down. */
    public AntiEntropy.RepairStats repairNext() {
        List<NodeInfo> others = ring.nodes().stream().filter(x -> !x.equals(self)).toList();
        NodeInfo peer = others.get(nextRepairPeer++ % others.size());
        if (!membership.isAlive(peer)) {
            return null;
        }
        try {
            return antiEntropy.syncWith(peer);
        } catch (Exception e) {
            return null;
        }
    }

    /** "periodic" commit-log mode: flush the logs to disk on a timer instead of on every write. */
    public void sync() {
        store.log().sync();
        hints.sync();
    }

    public LogStore.CompactionResult compact() {
        hints.compact();
        return store.compact();
    }

    @Override
    public void close() {
        executor.shutdownNow();
        store.close();
        hints.close();
    }
}
