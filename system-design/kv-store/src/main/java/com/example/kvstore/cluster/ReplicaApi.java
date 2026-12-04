package com.example.kvstore.cluster;

import com.example.kvstore.model.StoredRecord;
import com.example.kvstore.node.PutCommand;
import com.example.kvstore.node.PutResult;

import java.util.List;
import java.util.Map;

/** What one node offers the other nodes (served over HTTP under /internal, or in-process in tests). */
public interface ReplicaApi {

    /** Stores a replica's copy, or, with hintFor set, keeps it as a hint for that node. */
    void write(String key, StoredRecord record, String hintFor);

    /** This replica's full copy of the key (null if it has none). */
    StoredRecord read(String key);

    /** Hash of this replica's copy, for digest reads. */
    long digest(String key);

    /** Gossip exchange: merge the sender's heartbeats, answer with ours. */
    Map<String, Heartbeat> gossip(String from, Map<String, Heartbeat> heartbeats);

    /** Coordinate a put forwarded by a node that isn't a home replica of the key. */
    PutResult coordinatePut(PutCommand command);

    /** Merkle tree (heap layout) over the keys this node shares with peerId. */
    long[] merkleTree(String peerId);

    /** Key to digest for the keys this node shares with peerId that fall in the given leaves. */
    Map<String, Long> leafDigests(String peerId, List<Integer> leaves);
}
