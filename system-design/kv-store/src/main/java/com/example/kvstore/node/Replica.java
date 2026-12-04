package com.example.kvstore.node;

import com.example.kvstore.cluster.Heartbeat;
import com.example.kvstore.cluster.Membership;
import com.example.kvstore.cluster.ReplicaApi;
import com.example.kvstore.model.NodeInfo;
import com.example.kvstore.model.StoredRecord;
import com.example.kvstore.storage.HintStore;
import com.example.kvstore.storage.ReplicaStore;

import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/** The server side of {@link ReplicaApi}: what this node does when another node calls it. */
public final class Replica implements ReplicaApi {

    private final NodeInfo self;
    private final ReplicaStore store;
    private final HintStore hints;
    private final Membership membership;
    private final AntiEntropy antiEntropy;
    private final Supplier<Coordinator> coordinator;

    public Replica(NodeInfo self, ReplicaStore store, HintStore hints, Membership membership, AntiEntropy antiEntropy,
                   Supplier<Coordinator> coordinator) {
        this.self = self;
        this.store = store;
        this.hints = hints;
        this.membership = membership;
        this.antiEntropy = antiEntropy;
        this.coordinator = coordinator;
    }

    @Override
    public void write(String key, StoredRecord record, String hintFor) {
        if (hintFor != null && !hintFor.equals(self.id())) {
            hints.add(hintFor, key, record);    // not ours: hold it until hintFor is back
        } else {
            store.apply(key, record);
        }
    }

    @Override
    public StoredRecord read(String key) {
        return store.get(key);
    }

    @Override
    public long digest(String key) {
        return StoredRecord.digest(store.get(key));
    }

    @Override
    public Map<String, Heartbeat> gossip(String from, Map<String, Heartbeat> heartbeats) {
        membership.merge(heartbeats);
        return membership.heartbeats();
    }

    @Override
    public PutResult coordinatePut(PutCommand command) {
        return coordinator.get().put(command);
    }

    @Override
    public long[] merkleTree(String peerId) {
        return antiEntropy.treeFor(peerId).hashes();
    }

    @Override
    public Map<String, Long> leafDigests(String peerId, List<Integer> leaves) {
        return antiEntropy.leafDigests(peerId, leaves);
    }
}
