package com.example.kvstore.node;

import com.example.kvstore.model.NodeInfo;
import com.example.kvstore.model.StoredRecord;
import com.example.kvstore.ring.Ring;
import com.example.kvstore.storage.ReplicaStore;

import java.time.Duration;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.TimeUnit;

/**
 * Merkle-tree repair between two replicas: both build a tree over the keys they both own, compare hashes
 * top-down, and exchange only the keys under differing leaves. Catches what hints and read repair miss.
 */
public final class AntiEntropy {

    /** What one repair session did. */
    public record RepairStats(String peer, int leaves, int differingLeaves, int keysCompared, int keysRepaired) {
    }

    private final NodeInfo self;
    private final Ring ring;
    private final int n;
    private final ReplicaStore store;
    private final int depth;
    private Peers peers;
    private final Duration timeout;

    public AntiEntropy(NodeInfo self, Ring ring, int n, ReplicaStore store, int depth, Duration timeout) {
        this.self = self;
        this.ring = ring;
        this.n = n;
        this.store = store;
        this.depth = depth;
        this.timeout = timeout;
    }

    void bindPeers(Peers peers) {
        this.peers = peers;
    }

    /** Digests of the keys whose home replicas include both this node and the peer. */
    Map<String, Long> sharedDigests(String peerId) {
        Map<String, Long> out = new TreeMap<>();
        for (String key : store.keys()) {
            List<NodeInfo> home = ring.preferenceList(key, n);
            if (home.contains(self) && home.stream().anyMatch(h -> h.id().equals(peerId))) {
                out.put(key, StoredRecord.digest(store.get(key)));
            }
        }
        return out;
    }

    MerkleTree treeFor(String peerId) {
        return MerkleTree.build(sharedDigests(peerId), depth);
    }

    Map<String, Long> leafDigests(String peerId, List<Integer> leaves) {
        Set<Integer> wanted = new HashSet<>(leaves);
        Map<String, Long> out = new TreeMap<>();
        sharedDigests(peerId).forEach((k, d) -> {
            if (wanted.contains(MerkleTree.leafOf(k, depth))) {
                out.put(k, d);
            }
        });
        return out;
    }

    /** One repair session with a peer; afterwards both hold the merge of their copies of every shared key. */
    public RepairStats syncWith(NodeInfo peer) throws Exception {
        MerkleTree mine = treeFor(peer.id());
        long[] theirs = peers.call(peer, api -> api.merkleTree(self.id())).get(timeout.toMillis(), TimeUnit.MILLISECONDS);
        List<Integer> leaves = mine.differingLeaves(theirs);
        if (leaves.isEmpty()) {
            return new RepairStats(peer.id(), 1 << depth, 0, 0, 0);
        }
        Map<String, Long> remote = peers.call(peer, api -> api.leafDigests(self.id(), leaves)).get(timeout.toMillis(), TimeUnit.MILLISECONDS);
        Map<String, Long> local = leafDigests(peer.id(), leaves);
        Set<String> keys = new HashSet<>(remote.keySet());
        keys.addAll(local.keySet());
        int repaired = 0;
        for (String key : keys) {
            if (Objects.equals(local.get(key), remote.get(key))) {
                continue;
            }
            StoredRecord theirCopy = peers.call(peer, api -> api.read(key)).get(timeout.toMillis(), TimeUnit.MILLISECONDS);
            StoredRecord merged = store.apply(key, theirCopy);
            if (StoredRecord.digest(merged) != StoredRecord.digest(theirCopy)) {
                peers.call(peer, api -> {
                    api.write(key, merged, null);
                    return true;
                }).get(timeout.toMillis(), TimeUnit.MILLISECONDS);
            }
            repaired++;
        }
        return new RepairStats(peer.id(), 1 << depth, leaves.size(), keys.size(), repaired);
    }
}
