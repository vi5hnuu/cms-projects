package com.example.kvstore.model;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import static org.assertj.core.api.Assertions.assertThat;

class StoredRecordTest {

    static Sibling lww(String value, long ts, String writer) {
        return new Sibling(value, null, ts, writer, ts, 0);
    }

    static Sibling dotted(String value, String node, long counter) {
        return new Sibling(value, new Dot(node, counter), 0, node, 0, 0);
    }

    static VersionVector vv(Object... nodeCounter) {
        Map<String, Long> m = new TreeMap<>();
        for (int i = 0; i < nodeCounter.length; i += 2) {
            m.put((String) nodeCounter[i], ((Number) nodeCounter[i + 1]).longValue());
        }
        return new VersionVector(new TreeMap<>(m));
    }

    @Test
    void lastWriteWinsKeepsTheHighestTimestampInAnyMergeOrder() {
        StoredRecord a = new StoredRecord(List.of(lww("seq 42", 1_900, "n4")), null);
        StoredRecord b = new StoredRecord(List.of(lww("seq 41", 1_500, "n11")), null);
        assertThat(StoredRecord.merge(a, b)).isEqualTo(StoredRecord.merge(b, a));
        assertThat(StoredRecord.merge(a, b).liveValues(0)).containsExactly("seq 42");
    }

    @Test
    void onATimestampTieTheDeletionWins() {
        StoredRecord value = new StoredRecord(List.of(lww("x", 100, "n9")), null);
        StoredRecord delete = new StoredRecord(List.of(lww(null, 100, "n1")), null);
        assertThat(StoredRecord.merge(value, delete).liveValues(0)).isEmpty();
        assertThat(StoredRecord.merge(delete, value).liveValues(0)).isEmpty();
    }

    @Test
    void writesThatDidNotSeeEachOtherAreKeptAsSiblings() {
        // Two writers both read the empty state, then write through two different home replicas.
        StoredRecord fromN4 = new StoredRecord(List.of(dotted("cmd-17", "n4", 1)), vv("n4", 1));
        StoredRecord fromN11 = new StoredRecord(List.of(dotted("cmd-18", "n11", 1)), vv("n11", 1));
        StoredRecord merged = StoredRecord.merge(fromN4, fromN11);
        assertThat(merged.liveValues(0)).containsExactlyInAnyOrder("cmd-17", "cmd-18");
        assertThat(merged.context()).isEqualTo(vv("n4", 1, "n11", 1));
        assertThat(StoredRecord.merge(fromN11, fromN4)).isEqualTo(merged);
        assertThat(StoredRecord.merge(merged, merged)).isEqualTo(merged);
    }

    @Test
    void aWriteThatSawBothSiblingsReplacesThemEvenIfAReplicaGetsItBeforeOneOfThem() {
        StoredRecord fromN4 = new StoredRecord(List.of(dotted("cmd-17", "n4", 1)), vv("n4", 1));
        // The merging write, minted by n4 with the context {n4:1, n11:1} it read.
        StoredRecord resolved = new StoredRecord(List.of(dotted("both", "n4", 2)), vv("n4", 2, "n11", 1));
        StoredRecord lateN11 = new StoredRecord(List.of(dotted("cmd-18", "n11", 1)), vv("n11", 1));

        StoredRecord inOrder = StoredRecord.merge(StoredRecord.merge(fromN4, lateN11), resolved);
        StoredRecord lateArrival = StoredRecord.merge(StoredRecord.merge(fromN4, resolved), lateN11);
        assertThat(inOrder.liveValues(0)).containsExactly("both");
        assertThat(lateArrival).isEqualTo(inOrder);   // the late cmd-18 is covered by the context: dropped
    }

    @Test
    void contextsRoundTripThroughTheirOpaqueClientForm() {
        VersionVector v = vv("n4", 7, "n11", 2);
        assertThat(VersionVector.decode(v.encode())).isEqualTo(v);
        assertThat(VersionVector.decode("")).isEqualTo(VersionVector.EMPTY);
    }

    @Test
    void expiredValuesReadAsAbsentAndArePurgedOnlyAfterTheGracePeriod() {
        Sibling receipt = new Sibling("upload", null, 0, "n1", 0, 1_000);
        StoredRecord r = new StoredRecord(List.of(receipt), null);
        assertThat(r.liveValues(999)).containsExactly("upload");
        assertThat(r.liveValues(1_000)).isEmpty();
        assertThat(r.withoutPurgeable(1_500, 1_000)).isSameAs(r);
        assertThat(r.withoutPurgeable(2_000, 1_000)).isNull();
    }
}
