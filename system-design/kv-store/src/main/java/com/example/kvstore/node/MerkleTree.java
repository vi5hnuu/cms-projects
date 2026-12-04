package com.example.kvstore.node;

import com.example.kvstore.model.Hashing;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * A Merkle tree over a set of keys: 2^depth leaves, a key goes to the leaf picked by the top bits of its
 * token, a leaf hashes its keys' digests, and each inner node hashes its two children. Two replicas compare
 * roots first and descend only into subtrees that differ, so they find the differing keys while exchanging
 * a few hashes instead of the data. Stored in heap layout: node i has children 2i+1 and 2i+2.
 */
public final class MerkleTree {

    private final int depth;
    private final long[] hashes;

    private MerkleTree(int depth, long[] hashes) {
        this.depth = depth;
        this.hashes = hashes;
    }

    public static int leafOf(String key, int depth) {
        return (int) (Hashing.token(key) >>> (64 - depth));
    }

    /** @param digests key to record digest, for the keys this tree covers */
    public static MerkleTree build(Map<String, Long> digests, int depth) {
        int leaves = 1 << depth;
        List<TreeMap<String, Long>> buckets = new ArrayList<>();
        for (int i = 0; i < leaves; i++) {
            buckets.add(new TreeMap<>());
        }
        digests.forEach((k, d) -> buckets.get(leafOf(k, depth)).put(k, d));
        long[] h = new long[2 * leaves - 1];
        for (int i = 0; i < leaves; i++) {
            StringBuilder sb = new StringBuilder();
            buckets.get(i).forEach((k, d) -> sb.append(k).append('=').append(d).append('\n'));
            h[leaves - 1 + i] = sb.isEmpty() ? 0 : Hashing.hash64(sb.toString().getBytes(StandardCharsets.UTF_8));
        }
        for (int i = leaves - 2; i >= 0; i--) {
            h[i] = Hashing.combine(h[2 * i + 1], h[2 * i + 2]);
        }
        return new MerkleTree(depth, h);
    }

    public long[] hashes() {
        return hashes.clone();
    }

    public long root() {
        return hashes[0];
    }

    /** Leaves whose hashes differ from the other tree, found by descending only where the hashes differ. */
    public List<Integer> differingLeaves(long[] other) {
        List<Integer> out = new ArrayList<>();
        descend(0, other, out);
        return out;
    }

    private void descend(int i, long[] other, List<Integer> out) {
        if (hashes[i] == other[i]) {
            return;
        }
        int firstLeaf = (1 << depth) - 1;
        if (i >= firstLeaf) {
            out.add(i - firstLeaf);
            return;
        }
        descend(2 * i + 1, other, out);
        descend(2 * i + 2, other, out);
    }
}
