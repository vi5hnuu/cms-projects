package com.example.kvstore.node;

import com.example.kvstore.model.NodeInfo;
import com.example.kvstore.model.StoredRecord;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.Random;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Six in-JVM nodes in three zones: the behaviours articles 135-141 and 154-155 describe, one per test. */
class ClusterTest {

    @TempDir
    Path dir;
    TestCluster cluster;

    @BeforeEach
    void start() {
        cluster = new TestCluster(dir);
    }

    @AfterEach
    void stop() {
        cluster.close();
    }

    // ------------------------------------------------------------------ helpers

    PutResult put(String coordinator, String key, String value, String context, int w) {
        return cluster.node(coordinator).coordinator().put(new PutCommand(key, value, context, w, null, null));
    }

    ReadResult get(String coordinator, String key, int r) {
        return cluster.node(coordinator).coordinator().get(key, r);
    }

    List<String> home(String key) {
        return cluster.node("n1").ring().preferenceList(key, 3).stream().map(NodeInfo::id).toList();
    }

    String notHome(String key) {
        return TestCluster.NODES.stream().map(NodeInfo::id).filter(id -> !home(key).contains(id)).findFirst().orElseThrow();
    }

    StoredRecord local(String node, String key) {
        return cluster.node(node).store().get(key);
    }

    List<String> localValues(String node, String key) {
        StoredRecord r = local(node, key);
        return r == null ? List.of() : r.liveValues(cluster.clock.millis());
    }

    // ------------------------------------------------------------------ tests

    @Test
    void quorumReadReturnsTheLatestWriteBecauseReadAndWriteSetsOverlap() {
        Random random = new Random(42);
        for (int i = 0; i < 20; i++) {
            String key = "shadow:m-" + (4000 + i) + ":reported";
            List<String> home = home(key);
            String coordinator = notHome(key);
            put(coordinator, key, "v1", null, 3);

            // One home replica misses v2: its link from the coordinator drops the write. W = 2 still succeeds.
            String stale = home.get(random.nextInt(3));
            cluster.network.cut(coordinator, stale);
            put(coordinator, key, "v2", null, 2);
            cluster.network.healAll();

            // R + W <= N: a read of one replica can land on the stale one.
            assertThat(get(stale, key, 1).values()).containsExactly("v1");
            // R + W > N: any two replicas include one that acknowledged v2, from every coordinator.
            for (NodeInfo n : TestCluster.NODES) {
                assertThat(get(n.id(), key, 2).values()).as("R=2 via %s", n.id()).containsExactly("v2");
            }
        }
    }

    @Test
    void readRepairFixesAStaleReplicaBeforeAnswering() {
        String key = "receipt:u-90";
        String coordinator = notHome(key);
        String stale = home(key).get(2);
        put(coordinator, key, "old", null, 3);
        cluster.network.cut(coordinator, stale);
        put(coordinator, key, "new", null, 2);
        cluster.network.healAll();
        assertThat(localValues(stale, key)).containsExactly("old");

        ReadResult read = get(stale, key, 2);   // the stale replica coordinates and reads itself first

        assertThat(read.values()).containsExactly("new");
        assertThat(read.repairedReplicas()).containsExactly(stale);
        assertThat(localValues(stale, key)).containsExactly("new");
        assertThat(get(stale, key, 2).repairedReplicas()).isEmpty();   // digests match now
    }

    @Test
    void lastWriteWinsKeepsOnlyTheHighestTimestamp() {
        String key = "shadow:m-4471:reported";
        List<String> home = home(key);
        // Two "concurrent" writes, neither aware of the other; the gateway supplies its own timestamps.
        cluster.node(home.get(0)).coordinator().put(new PutCommand(key, "seq 42", null, 2, null, 1_900L));
        cluster.node(home.get(1)).coordinator().put(new PutCommand(key, "seq 41 (late)", null, 2, null, 1_500L));

        assertThat(get(home.get(2), key, 3).values()).containsExactly("seq 42");
    }

    @Test
    void concurrentWritesToAVersionVectorKeyBecomeSiblingsAndAWriteWithTheContextMergesThem() {
        String key = "shadow:m-4471:desired";
        List<String> home = home(key);
        String before = get(home.get(0), key, 2).context();   // both writers read the same (empty) state

        put(home.get(0), key, "cmd-17 set-tariff", before, 2);
        put(home.get(1), key, "cmd-18 reboot", before, 2);
        put(home.get(0), key, "cmd-19 firmware", before, 2);   // same coordinator, still concurrent: its own dot

        ReadResult read = get(home.get(2), key, 2);
        assertThat(read.values()).containsExactlyInAnyOrder("cmd-17 set-tariff", "cmd-18 reboot", "cmd-19 firmware");

        // The client merges the siblings and writes back with the context it read: one value remains.
        put(home.get(1), key, "cmd-17+18+19", read.context(), 2);
        assertThat(get(home.get(2), key, 2).values()).containsExactly("cmd-17+18+19");
        for (String h : home) {
            assertThat(localValues(h, key)).as("replica %s", h).containsExactly("cmd-17+18+19");
        }
    }

    @Test
    void aVersionVectorWriteSentToANonHomeNodeIsForwardedToAHomeReplicaThatMintsTheDot() {
        String key = "shadow:m-0777:desired";
        String outsider = notHome(key);

        PutResult result = put(outsider, key, "cmd-1", null, 2);

        assertThat(home(key)).contains(result.coordinator());
        StoredRecord rec = local(result.coordinator(), key);
        assertThat(rec.siblings().getFirst().dot().node()).isEqualTo(result.coordinator());
        assertThat(local(outsider, key)).isNull();
    }

    @Test
    void writesToADownReplicaGoToAFallbackInItsZoneAndAreReplayedWhenItReturns() {
        String key = "shadow:m-4471:reported";
        List<String> home = home(key);
        String down = home.get(2);
        String coordinator = home.get(0);
        put(coordinator, key, "before outage", null, 3);

        cluster.stop(down);
        cluster.awaitDown(down);
        PutResult result = put(coordinator, key, "during outage", null, 2);

        // Sloppy quorum: the copy for the down node went to a live node of the same zone, tagged with a hint.
        String hintLine = result.sentTo().stream().filter(s -> s.contains("hint for " + down)).findFirst().orElseThrow();
        String fallback = hintLine.substring(0, hintLine.indexOf(' '));
        assertThat(cluster.info(fallback).zone()).isEqualTo(cluster.info(down).zone());
        assertThat(cluster.node(fallback).handoff().pending()).containsEntry(down, 1);
        assertThat(local(fallback, key)).isNull();   // a hint is held apart, not served as the fallback's own data
        assertThat(get(home.get(1), key, 2).values()).containsExactly("during outage");

        cluster.restart(down);
        assertThat(localValues(down, key)).containsExactly("before outage");   // recovered from its log
        cluster.awaitUp(down);

        assertThat(cluster.replayAllHints()).isEqualTo(1);
        assertThat(localValues(down, key)).containsExactly("during outage");
        assertThat(cluster.node(fallback).handoff().pending()).isEmpty();
    }

    @Test
    void merkleTreeRepairBringsAReplicaThatMissedWritesBackInSync() throws Exception {
        String isolated = "n3";
        for (NodeInfo n : TestCluster.NODES) {
            if (!n.id().equals(isolated)) {
                cluster.network.cut(isolated, n.id());
            }
        }
        // n3 is unreachable but not yet judged down (no gossip runs), so no hints: its writes are simply lost.
        for (int i = 0; i < 300; i++) {
            put("n1", "receipt:u-" + i, "upload " + i, null, 2);
        }
        cluster.network.healAll();
        long missing = countMissing(isolated);
        assertThat(missing).isGreaterThan(50);

        int repaired = 0;
        for (NodeInfo peer : TestCluster.NODES) {
            if (!peer.id().equals(isolated)) {
                AntiEntropy.RepairStats stats = cluster.node(isolated).antiEntropy().syncWith(peer);
                assertThat(stats.differingLeaves()).isLessThanOrEqualTo(stats.leaves());
                repaired += stats.keysRepaired();
            }
        }
        // Every key n3 missed is repaired once per peer that shares it; afterwards nothing differs.
        assertThat(repaired).isGreaterThanOrEqualTo((int) missing);
        assertThat(countMissing(isolated)).isZero();
        for (NodeInfo peer : TestCluster.NODES) {
            if (!peer.id().equals(isolated)) {
                assertThat(cluster.node(isolated).antiEntropy().syncWith(peer).differingLeaves()).isZero();
            }
        }
        for (int i = 0; i < 300; i++) {
            String key = "receipt:u-" + i;
            long d = StoredRecord.digest(local(home(key).getFirst(), key));
            for (String h : home(key)) {
                assertThat(StoredRecord.digest(local(h, key))).as("%s on %s", key, h).isEqualTo(d);
            }
        }
    }

    private long countMissing(String node) {
        long missing = 0;
        for (int i = 0; i < 300; i++) {
            String key = "receipt:u-" + i;
            if (home(key).contains(node) && local(node, key) == null) {
                missing++;
            }
        }
        return missing;
    }

    @Test
    void theClusterKeepsAcceptingReadsAndWritesWithAWholeZoneDown() {
        cluster.stop("n5");
        cluster.stop("n6");
        cluster.awaitDown("n5");
        cluster.awaitDown("n6");

        for (int i = 0; i < 100; i++) {
            String key = "shadow:m-" + i + ":reported";
            PutResult r = put("n1", key, "state " + i, null, 2);
            assertThat(r.acks()).isEqualTo(2);
            assertThat(r.sentTo()).hasSize(3).anyMatch(s -> s.contains("hint for n5") || s.contains("hint for n6"));
            assertThat(get("n3", key, 2).values()).containsExactly("state " + i);
        }

        cluster.restart("n5");
        cluster.restart("n6");
        cluster.awaitUp("n5");
        cluster.awaitUp("n6");
        assertThat(cluster.replayAllHints()).isEqualTo(100);
        for (int i = 0; i < 100; i++) {
            String key = "shadow:m-" + i + ":reported";
            for (String h : home(key)) {
                assertThat(localValues(h, key)).as("%s on %s", key, h).containsExactly("state " + i);
            }
        }
    }

    @Test
    void tooFewLiveNodesIsUnavailableAndWritesNothingButMissingAcksIsATimeoutWithUnknownOutcome() {
        String key = "receipt:u-12";
        List<String> home = home(key);

        // Timeout: all three replicas were sent the write, one link drops it, W = 3 can't be met in time.
        String coordinator = notHome(key);
        cluster.network.cut(coordinator, home.get(1));
        assertThatThrownBy(() -> put(coordinator, key, "maybe", null, 3)).isInstanceOf(WriteTimeout.class);
        cluster.network.healAll();
        assertThat(get(home.get(0), key, 2).values()).containsExactly("maybe");   // it did land on two replicas

        // Unavailable: with four nodes down, there aren't three live nodes to send to, so nothing is sent.
        for (String id : List.of("n2", "n3", "n4", "n6")) {
            cluster.stop(id);
        }
        for (String id : List.of("n2", "n3", "n4", "n6")) {
            cluster.awaitDown(id);
        }
        assertThatThrownBy(() -> put("n1", "receipt:u-13", "never", null, 3)).isInstanceOf(Unavailable.class);
        assertThat(local("n1", "receipt:u-13")).isNull();
        assertThat(local("n5", "receipt:u-13")).isNull();
    }

    @Test
    void gossipAndThePhiDetectorMarkAStoppedNodeDownAndARestartedNodeUp() {
        assertThat(cluster.allRunningSee("n4", true)).isTrue();
        cluster.stop("n4");
        int rounds = cluster.awaitDown("n4");
        // Gossiped heartbeats reach each node about once a second, and phi 8 needs a silence of ~18 mean
        // intervals, so detection takes on the order of 10-40 one-second rounds, never just one.
        assertThat(rounds).isBetween(10, 60);
        cluster.restart("n4");
        assertThat(cluster.awaitUp("n4")).isLessThanOrEqualTo(10);
    }

    @Test
    void ttlValuesDisappearFromReadsAndCompactionDropsThemAfterTheGracePeriod() {
        String key = "receipt:u-777";
        cluster.node("n1").coordinator().put(new PutCommand(key, "upload", null, 3, 30L, null));
        assertThat(get("n1", key, 2).values()).containsExactly("upload");

        cluster.gossipFor(31);   // 31 seconds pass, with gossip so the nodes keep seeing each other
        assertThat(get("n1", key, 2).values()).isEmpty();   // expired: absent, though still on disk

        cluster.clock.advance(java.time.Duration.ofHours(1));   // past the grace period (compaction is local, no gossip needed)
        for (String h : home(key)) {
            assertThat(local(h, key)).isNotNull();
            cluster.node(h).compact();
            assertThat(local(h, key)).as("after compaction on %s", h).isNull();
        }
    }
}
