package com.example.video;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.beans.factory.annotation.Autowired;

/** The DAG table on its own (article 306): dependencies, SKIP LOCKED, leases, fencing, retries. */
class JobQueueIT extends IntegrationTest {
    private static final AtomicInteger VIDEOS = new AtomicInteger();

    @Autowired TransactionTemplate tx;

    /** A processing video with the given steps enqueued; nothing else in the queue can be due before it. */
    String videoWith(Pipeline.Step... steps) {
        String id = "jq" + "%09d".formatted(VIDEOS.incrementAndGet());
        db.sql("INSERT INTO videos (id, title, status, created_at) VALUES (?, 't', 'processing', ?)")
                .params(id, OffsetDateTime.now(clock)).update();
        tx.executeWithoutResult(s -> queue.enqueue(id, List.of(steps)));
        return id;
    }

    /** Claims the next job, which must belong to this test's video (earlier tests' jobs are parked). */
    Optional<Job> claim(String videoId) {
        Optional<Job> j = queue.claim();
        j.ifPresent(job -> assertThat(job.videoId()).isEqualTo(videoId));
        return j;
    }

    static Pipeline.Step step(String name, int priority, String... deps) {
        return new Pipeline.Step(name, priority, List.of(deps));
    }

    @Test
    void aJobWaitsUntilEveryDependencyIsDone() {
        String v = videoWith(step("a", 1), step("b", 1), step("join", 1, "a", "b"));
        Job a = claim(v).orElseThrow(), b = claim(v).orElseThrow();
        assertThat(List.of(a.name(), b.name())).containsExactly("a", "b");
        assertThat(claim(v)).isEmpty();                              // join waits for both

        queue.complete(a, "A", List.of());
        assertThat(claim(v)).isEmpty();
        queue.complete(b, "B", List.of());
        assertThat(claim(v).orElseThrow().name()).isEqualTo("join");
        assertThat(queue.outputs(v, "")).containsEntry("a", "A").containsEntry("b", "B");
    }

    @Test
    void version1WorkGoesFirstWhateverTheInsertOrder() {
        String v = videoWith(step("encode/h264_720/0", 2), step("encode/h264_240/0", 1));
        assertThat(claim(v).orElseThrow().name()).isEqualTo("encode/h264_240/0");
    }

    @Test
    void concurrentWorkersNeverClaimTheSameJob() throws Exception {
        Pipeline.Step[] steps = new Pipeline.Step[20];
        for (int i = 0; i < steps.length; i++) steps[i] = step("t" + i, 1);
        String v = videoWith(steps);

        List<Optional<Job>> claimed = UploadIT.concurrently(20, queue::claim);

        List<Long> ids = claimed.stream().flatMap(Optional::stream).filter(j -> j.videoId().equals(v)).map(Job::id).toList();
        assertThat(ids).hasSize(20).doesNotHaveDuplicates();
    }

    @Test
    void anExpiredLeaseIsTakenOverAndTheOldWorkerCannotFinish() {
        String v = videoWith(step("encode/h264_240/0", 1));
        Job first = claim(v).orElseThrow();                          // this worker then freezes or dies
        assertThat(claim(v)).isEmpty();

        clock.advance(JobQueue.LEASE.plusSeconds(1));
        Job second = claim(v).orElseThrow();
        assertThat(second.id()).isEqualTo(first.id());
        assertThat(second.attempt()).isEqualTo(2);

        assertThat(queue.complete(first, "stale", List.of(step("should-not-exist", 1)))).isFalse();
        assertThat(queue.complete(second, "fresh", List.of())).isTrue();
        assertThat(queue.outputs(v, "encode/")).containsEntry("encode/h264_240/0", "fresh");
        assertThat(jobs(v, "should-not-exist")).isZero();
    }

    @Test
    void failuresAreRetriedWithBackoffThenFailTheVideo() {
        String v = videoWith(step("encode/h264_240/0", 1), step("encode/h264_360/0", 1));
        Job a1 = claim(v).orElseThrow();
        queue.fail(a1, "boom", false);                               // retry in 5 s

        Job other = claim(v).orElseThrow();                          // meanwhile the next job runs
        assertThat(other.name()).isEqualTo("encode/h264_360/0");
        queue.fail(other, "boom", false);
        assertThat(claim(v)).isEmpty();

        clock.advance(Duration.ofSeconds(5));
        Job a2 = claim(v).orElseThrow();
        assertThat(a2.attempt()).isEqualTo(2);
        queue.fail(a2, "boom", false);                               // retry in 10 s
        clock.advance(Duration.ofSeconds(9));
        Optional<Job> b2 = claim(v);
        assertThat(b2.orElseThrow().name()).isEqualTo("encode/h264_360/0");   // due again; a isn't yet
        assertThat(claim(v)).isEmpty();
        clock.advance(Duration.ofSeconds(1));
        Job a3 = claim(v).orElseThrow();
        assertThat(a3.attempt()).isEqualTo(3);
        queue.fail(a3, "boom", false);                               // out of attempts

        assertThat(db.sql("SELECT state FROM jobs WHERE video_id = ? ORDER BY name").param(v).query(String.class).list())
                .containsExactly("failed", "running");               // b2 still holds its lease
        assertThat(db.sql("SELECT status || ': ' || failure_reason FROM videos WHERE id = ?").param(v).query(String.class).single())
                .isEqualTo("failed: encode/h264_240/0: boom");
    }
}
