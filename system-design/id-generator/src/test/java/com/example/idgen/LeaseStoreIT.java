package com.example.idgen;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Claims and renewals on a real PostgreSQL. Each test uses its own region (the running app's
 * LeaseKeeper holds a number in region 1). Instead of waiting a minute, a test moves a lease's
 * expiry into the past in the table, which is what the passing of time does to it.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(Postgres.class)
class LeaseStoreIT {
    @Autowired LeaseStore store;
    @Autowired JdbcClient jdbc;

    /** The lease of (region, node) expired this many seconds ago. */
    void expired(int region, int node, int secondsAgo) {
        jdbc.sql("UPDATE id_workers SET expires_at = now() - make_interval(secs => :s) WHERE region = :r AND worker = :n")
                .param("s", secondsAgo).param("r", region).param("n", node).update();
    }

    /** Every number in the region taken, as when 128 nodes run (or crash-loop). */
    void fill(int region) {
        for (int i = 0; i < IdLayout.NODES_PER_REGION; i++) assertThat(store.claim(region, "filler", 1_000)).isPresent();
    }

    @Test
    void concurrentClaimsNeverGetTheSameNumber() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(16);
        List<Callable<Optional<LeaseStore.Claimed>>> claims = new ArrayList<>();
        for (int i = 0; i < 16; i++) {
            String holder = "node-" + i;
            claims.add(() -> store.claim(2, holder, 1_000));
        }
        Set<Integer> nodes = new HashSet<>();
        for (Future<Optional<LeaseStore.Claimed>> f : pool.invokeAll(claims)) {
            LeaseStore.Claimed c = f.get().orElseThrow();
            assertThat(c.generation()).isEqualTo(1);
            nodes.add(c.node());
        }
        pool.shutdown();
        assertThat(nodes).hasSize(16);   // FOR UPDATE SKIP LOCKED: no two claimers share a row
    }

    @Test
    void fullRegionClaimsNothingAndQuarantineKeepsAFreedNumberOut() {
        fill(3);
        assertThat(store.claim(3, "late", 1_000)).isEmpty();

        expired(3, 42, 30);                                   // expired, still in quarantine
        assertThat(store.claim(3, "late", 1_000)).isEmpty();

        expired(3, 42, 61);                                   // past the 60 s quarantine
        LeaseStore.Claimed c = store.claim(3, "late", 1_000).orElseThrow();
        assertThat(c.node()).isEqualTo(42);
        assertThat(c.generation()).isEqualTo(2);
    }

    @Test
    void notBeforeIsAboveEverythingTheEarlierHolderMayHaveUsed() {
        fill(4);
        // The holder of number 7 reported using ms 5,000 and promised never to pass ms 9,000.
        assertThat(store.renew(4, 7, 1, 5_000, 9_000)).isPresent();
        expired(4, 7, 61);
        LeaseStore.Claimed next = store.claim(4, "next", 2_000).orElseThrow();
        assertThat(next.node()).isEqualTo(7);
        assertThat(next.notBeforeMs()).isEqualTo(9_001);
    }

    @Test
    void aStaleGenerationCannotRenew() {
        fill(5);
        assertThat(store.renew(5, 9, 1, 0, 1_000)).isPresent();   // generation 1 renews while valid
        expired(5, 9, 61);
        assertThat(store.renew(5, 9, 1, 0, 1_000)).isEmpty();     // expired: refused
        LeaseStore.Claimed taken = store.claim(5, "new", 1_000).orElseThrow();
        assertThat(taken.generation()).isEqualTo(2);
        assertThat(store.renew(5, 9, 1, 0, 1_000)).isEmpty();     // generation 1 can never come back
        assertThat(store.renew(5, 9, 2, 0, 1_000)).isPresent();
    }
}
