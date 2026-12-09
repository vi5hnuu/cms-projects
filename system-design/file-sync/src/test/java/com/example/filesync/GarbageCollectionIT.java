package com.example.filesync;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.support.TransactionTemplate;

/** Article 309's collector: mark and sweep with a 7-day grace period, and its race with a commit. */
class GarbageCollectionIT extends IntegrationTest {
    @Autowired BlockCollector collector;
    @Autowired Blocks blocks;
    @Autowired TransactionTemplate tx;

    @Test
    void collectsOnlyUnusedBlocksThatNobodyTouchedForTheGracePeriod() {
        long ns = newNamespace();
        byte[] a1f3 = bytes(21, 1000), b27c = bytes(22, 1000), c90e = bytes(23, 500), b5d1 = bytes(24, 1000),
               c7e2 = bytes(25, 1000), dead = bytes(26, 1000), x77aa = bytes(27, 1000);
        String path = "/Projects/garden-plan.xlsx";

        clock.set("2026-10-25T09:00:00Z");                    // rev 1
        for (byte[] b : List.of(a1f3, b27c, c90e)) upload(ns, b);
        String f = commit(ns, null, path, 0, "laptop", h(a1f3), h(b27c), h(c90e)).body().get("file_id").asString();
        clock.set("2026-10-31T09:00:00Z");                    // rev 2: rev 1 stays restorable until 30 Nov 09:00
        upload(ns, b5d1);
        commit(ns, f, path, 1, "laptop", h(a1f3), h(b5d1), h(c90e));
        clock.set("2026-11-20T10:00:00Z");                    // rev 3: rev 2 stays restorable until 20 Dec 10:00
        upload(ns, c7e2);
        commit(ns, f, path, 2, "laptop", h(a1f3), h(c7e2), h(c90e));
        clock.set("2026-11-24T08:00:00Z");                    // uploaded, never committed (lid closed)
        upload(ns, dead);
        clock.set("2026-12-01T11:55:00Z");                    // uploaded 5 minutes ago, commit not here yet
        upload(ns, x77aa);

        clock.set("2026-12-01T12:00:00Z");
        assertThat(collector.collect(ns)).containsExactlyInAnyOrder(h(b27c), h(dead));
        for (byte[] kept : List.of(a1f3, c90e, b5d1, c7e2, x77aa)) assertThat(stored(ns, h(kept))).isTrue();

        // A device that still believed h-b27c was stored commits it: the commit's touch finds it missing -> 422,
        // and after a re-upload the commit goes through. Nothing points at a deleted block.
        Reply stale = commit(ns, f, path, 3, "laptop", h(a1f3), h(b27c), h(c90e));
        assertThat(stale.status()).isEqualTo(422);
        assertThat(strings(stale.body().get("missing"))).containsExactly(h(b27c));
        upload(ns, b27c);
        assertThat(commit(ns, f, path, 3, "laptop", h(a1f3), h(b27c), h(c90e)).status()).isEqualTo(200);
    }

    /**
     * Commit first: the commit has touched block X in its open transaction when the collector runs. The collector
     * deletes the other candidate Y at once, waits on X's row lock, and once the commit ends re-checks X's new
     * last_seen and keeps it.
     */
    @Test
    void aCollectorRacingACommitWaitsAndKeepsTheBlock() throws Exception {
        long ns = newNamespace();
        byte[] x = bytes(31, 1000), y = bytes(32, 1000);
        clock.set("2026-11-01T12:00:00Z");
        upload(ns, x);
        upload(ns, y);                                        // both unused and a month old: candidates
        clock.set("2026-12-01T12:00:00Z");

        CountDownLatch touched = new CountDownLatch(1), finish = new CountDownLatch(1);
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            Future<?> commit = pool.submit(() -> tx.executeWithoutResult(status -> {
                assertThat(blocks.touch(ns, List.of(h(x)), clock.instant())).isEqualTo(Set.of(h(x)));
                touched.countDown();
                try { finish.await(); } catch (InterruptedException e) { throw new IllegalStateException(e); }
            }));
            touched.await();
            Future<List<String>> collection = pool.submit(() -> collector.collect(ns));

            await().atMost(Duration.ofSeconds(10)).until(() -> db.sql("""
                    SELECT count(*) FROM pg_stat_activity
                    WHERE wait_event_type = 'Lock' AND query LIKE 'DELETE FROM blocks%'""")
                    .query(Integer.class).single() == 1);           // the collector is blocked on X's row lock
            finish.countDown();
            commit.get();

            assertThat(collection.get()).containsExactly(h(y));
        }
        assertThat(stored(ns, h(x))).isTrue();
        assertThat(stored(ns, h(y))).isFalse();
    }

    static String h(byte[] b) {
        return Blocks.sha256(b);
    }
}
