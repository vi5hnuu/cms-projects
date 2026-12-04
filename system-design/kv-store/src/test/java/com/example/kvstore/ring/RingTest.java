package com.example.kvstore.ring;

import com.example.kvstore.model.NodeInfo;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

class RingTest {

    static final List<NodeInfo> NODES = List.of(
            new NodeInfo("n1", "zone-a", ""), new NodeInfo("n2", "zone-a", ""),
            new NodeInfo("n3", "zone-b", ""), new NodeInfo("n4", "zone-b", ""),
            new NodeInfo("n5", "zone-c", ""), new NodeInfo("n6", "zone-c", ""));

    @Test
    void everyPreferenceListHasOneReplicaInEachZoneStartingAtTheKeysOwner() {
        Ring ring = new Ring(NODES, 16);
        for (int i = 0; i < 2000; i++) {
            String key = "shadow:m-" + i + ":reported";
            List<NodeInfo> home = ring.preferenceList(key, 3);
            assertThat(home).hasSize(3);
            assertThat(home.stream().map(NodeInfo::zone).collect(Collectors.toSet())).hasSize(3);
            assertThat(home.getFirst()).isEqualTo(ring.walk(key).getFirst());
        }
    }

    @Test
    void everyNodeComputesTheSameRingWhateverOrderItListsTheNodesIn() {
        List<NodeInfo> shuffled = new ArrayList<>(NODES);
        Collections.reverse(shuffled);
        Ring a = new Ring(NODES, 16);
        Ring b = new Ring(shuffled, 16);
        for (int i = 0; i < 500; i++) {
            assertThat(b.preferenceList("k" + i, 3)).isEqualTo(a.preferenceList("k" + i, 3));
        }
    }

    @Test
    void virtualNodesEvenOutHowMuchOfTheRingEachNodeOwns() {
        double spreadWithOne = spread(new Ring(NODES, 1).ownership());
        double spreadWith16 = spread(new Ring(NODES, 16).ownership());
        double spreadWith256 = spread(new Ring(NODES, 256).ownership());
        // Largest share divided by smallest: more tokens per node, closer to an equal 1/6 each.
        assertThat(spreadWith16).isLessThan(spreadWithOne);
        assertThat(spreadWith256).isLessThan(spreadWith16).isLessThan(1.5);
        assertThat(new Ring(NODES, 16).ownership().values().stream().mapToDouble(Double::doubleValue).sum())
                .isCloseTo(1.0, org.assertj.core.data.Offset.offset(1e-9));
    }

    @Test
    void addingANodeMovesOnlyTheKeysItNowOwns() {
        Ring before = new Ring(NODES, 16);
        List<NodeInfo> grown = new ArrayList<>(NODES);
        grown.add(new NodeInfo("n7", "zone-a", ""));
        Ring after = new Ring(grown, 16);
        int moved = 0;
        for (int i = 0; i < 10_000; i++) {
            String key = "k" + i;
            NodeInfo was = before.walk(key).getFirst();
            NodeInfo now = after.walk(key).getFirst();
            if (!was.equals(now)) {
                assertThat(now.id()).isEqualTo("n7");   // keys only ever move to the new node
                moved++;
            }
        }
        assertThat(moved).isBetween(500, 2500);   // about 1/7 of 10,000, not most of them as with hash mod N
    }

    private static double spread(Map<String, Double> shares) {
        Set<Double> values = Set.copyOf(shares.values());
        return Collections.max(values) / Collections.min(values);
    }
}
