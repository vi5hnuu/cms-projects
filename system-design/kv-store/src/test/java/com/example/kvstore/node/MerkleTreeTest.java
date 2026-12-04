package com.example.kvstore.node;

import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.TreeMap;

import static org.assertj.core.api.Assertions.assertThat;

class MerkleTreeTest {

    static Map<String, Long> digests(int count) {
        Map<String, Long> m = new TreeMap<>();
        for (int i = 0; i < count; i++) {
            m.put("receipt:u-" + i, (long) i * 31);
        }
        return m;
    }

    @Test
    void identicalDataGivesIdenticalTrees() {
        MerkleTree a = MerkleTree.build(digests(1000), 6);
        MerkleTree b = MerkleTree.build(digests(1000), 6);
        assertThat(a.root()).isEqualTo(b.root());
        assertThat(a.differingLeaves(b.hashes())).isEmpty();
    }

    @Test
    void oneChangedKeyIsFoundInExactlyOneLeaf() {
        Map<String, Long> changed = digests(1000);
        changed.put("receipt:u-500", -1L);
        MerkleTree a = MerkleTree.build(digests(1000), 6);
        MerkleTree b = MerkleTree.build(changed, 6);
        assertThat(a.root()).isNotEqualTo(b.root());
        assertThat(a.differingLeaves(b.hashes())).containsExactly(MerkleTree.leafOf("receipt:u-500", 6));
    }

    @Test
    void aMissingKeyIsADifferenceToo() {
        Map<String, Long> missing = digests(1000);
        missing.remove("receipt:u-7");
        assertThat(MerkleTree.build(digests(1000), 6).differingLeaves(MerkleTree.build(missing, 6).hashes()))
                .containsExactly(MerkleTree.leafOf("receipt:u-7", 6));
    }
}
