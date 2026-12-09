package com.example.objectstore;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import org.junit.jupiter.api.Test;

/** Orphaned bytes are deleted, and never bytes a commit will reference: commit deadline 6 h, sweep age 24 h (340). */
class OrphanSweepIT extends IntegrationTest {

    @Test
    void failedUploadBytesAreSweptOnlyAfterTheMinimumAge() throws Exception {
        byte[] keep = randomBytes(2 * SEGMENT, 10);
        put("keep.jpg", keep);
        ObjectId kept = objectIdOf("keep.jpg");
        ObjectId orphan = orphanFrom(() -> put("crash.jpg", randomBytes(2 * SEGMENT, 11), "x-amz-checksum-crc32c", "AAAAAA=="));

        sweepAllNodes();
        assertThat(onEveryNode(orphan)).isTrue();                     // too young to judge
        clock.advance(Duration.ofHours(23));
        sweepAllNodes();
        assertThat(onEveryNode(orphan)).isTrue();
        clock.advance(Duration.ofHours(2));
        sweepAllNodes();
        assertThat(idsOnNodes()).doesNotContain(orphan).contains(kept);
        assertThat(get("keep.jpg").body()).isEqualTo(keep);
    }

    @Test
    void anUploadStillInFlightIsNeverSwept() throws Exception {
        byte[] body = randomBytes(3 * SEGMENT, 12);
        Set<ObjectId> before = idsOnNodes();
        CountDownLatch resume = new CountDownLatch(1);
        CompletableFuture<HttpResponse<String>> upload = putStream("slow.mov", () -> StagedBody.pausedAt(body, 2 * SEGMENT, resume));
        await().until(() -> idsOnNodes().size() > before.size());

        clock.advance(Duration.ofHours(5));                           // slow, but inside the commit deadline
        sweepAllNodes();                                              // born 5 h ago: not old enough to judge
        resume.countDown();
        assertThat(upload.join().statusCode()).isEqualTo(200);
        assertThat(get("slow.mov").body()).isEqualTo(body);
    }

    @Test
    void anUploadPastTheCommitDeadlineIsRefusedThenSwept() throws Exception {
        byte[] body = randomBytes(3 * SEGMENT, 13);
        Set<ObjectId> before = idsOnNodes();
        // Once the first segments are on the nodes, 7 hours pass before the client sends the rest.
        Runnable sevenHoursLater = () -> {
            await().until(() -> idsOnNodes().size() > before.size());
            clock.advance(Duration.ofHours(7));
        };
        HttpResponse<String> r = putStream("very-slow.mov", () -> new StagedBody(body, 2 * SEGMENT, sevenHoursLater)).join();

        assertThat(r.statusCode()).isEqualTo(400);
        assertThat(r.body()).contains("RequestTimeout");
        assertThat(get("very-slow.mov").statusCode()).isEqualTo(404);
        Set<ObjectId> refused = new HashSet<>(idsOnNodes());
        refused.removeAll(before);
        assertThat(refused).hasSize(1);

        clock.advance(Duration.ofHours(18));                          // 25 h after its birth
        sweepAllNodes();
        assertThat(idsOnNodes()).doesNotContainAnyElementsOf(refused);
    }

    @Test
    void overwrittenAndDeletedBytesAreSweptButTheCurrentVersionStays() throws Exception {
        put("avatar.png", randomBytes(SEGMENT, 14));
        ObjectId old = objectIdOf("avatar.png");
        byte[] current = randomBytes(SEGMENT, 15);
        put("avatar.png", current);
        ObjectId now = objectIdOf("avatar.png");
        put("tmp.png", randomBytes(SEGMENT, 16));
        ObjectId deleted = objectIdOf("tmp.png");
        assertThat(delete("tmp.png").statusCode()).isEqualTo(204);

        clock.advance(Duration.ofHours(25));
        sweepAllNodes();
        assertThat(idsOnNodes()).doesNotContain(old, deleted).contains(now);
        assertThat(get("avatar.png").body()).isEqualTo(current);
    }

    private static ObjectId orphanFrom(Runnable failedPut) throws Exception {
        Set<ObjectId> before = idsOnNodes();
        failedPut.run();
        Set<ObjectId> added = new HashSet<>(idsOnNodes());
        added.removeAll(before);
        assertThat(added).hasSize(1);
        return added.iterator().next();
    }
}
