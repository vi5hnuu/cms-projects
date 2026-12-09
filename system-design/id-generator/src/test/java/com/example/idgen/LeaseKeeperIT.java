package com.example.idgen;

import static com.example.idgen.IdLayout.EPOCH_MS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * One node's whole lease cycle on a real PostgreSQL: the clock check before claiming, not_before
 * on the generator, drain on skew, and a lost lease. The node's clock is a TestClock set to real time
 * (the store's now() is real), then moved by hand.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(Postgres.class)
class LeaseKeeperIT {
    @Autowired LeaseStore store;
    @Autowired JdbcClient jdbc;

    TestClock clock = new TestClock(System.currentTimeMillis());
    IdGenerator generator = new IdGenerator(clock);

    LeaseKeeper node(int region) {
        clock.set(System.currentTimeMillis());
        return new LeaseKeeper(store, generator, clock, region, "test-node");
    }

    @Test
    void refusesToClaimWithAClockFarFromTheStore() {
        LeaseKeeper keeper = node(7);
        clock.advance(2_000);                                 // 2 s ahead of the lease store
        keeper.tick();
        assertThat(generator.lease()).isEqualTo(Lease.NONE);
        assertThatThrownBy(() -> generator.next(1)).isInstanceOf(LeaseLostException.class);

        clock.set(System.currentTimeMillis());                // back in agreement
        keeper.tick();
        assertThat(generator.lease().region()).isEqualTo(7);
        assertThat(IdLayout.decode(generator.next(1)[0]).region()).isEqualTo(7);
    }

    @Test
    void aRenewalThatShowsSkewDrainsTheNode() {
        LeaseKeeper keeper = node(7);
        keeper.tick();
        generator.next(1);
        clock.advance(1_500);                                 // the clock drifted 1.5 s ahead
        keeper.tick();                                        // renewal: store's now() disagrees
        assertThatThrownBy(() -> generator.next(1)).isInstanceOf(LeaseLostException.class);
    }

    @Test
    void theNextHolderStartsAfterTheOldDeadline() {
        for (int i = 0; i < IdLayout.NODES_PER_REGION; i++) store.claim(0, "filler", 1_000);
        LeaseKeeper keeper = node(0);
        // Number 3's old holder promised to stay below a deadline 3 s ahead of our clock.
        long oldDeadline = clock.millis() - EPOCH_MS + 3_000;
        jdbc.sql("UPDATE id_workers SET deadline_ms = :d, expires_at = now() - interval '61 s' WHERE region = 0 AND worker = 3")
                .param("d", oldDeadline).update();

        keeper.tick();
        assertThat(generator.lease().node()).isEqualTo(3);
        assertThat(generator.lease().notBeforeMs()).isEqualTo(oldDeadline + 1);
        assertThatThrownBy(() -> generator.next(1)).isInstanceOf(ClockBehindException.class);  // drains

        clock.advance(3_001);
        long id = generator.next(1)[0];
        assertThat(id >>> 22).isEqualTo(oldDeadline + 1);     // the first ID is above the old range
    }

    @Test
    void aLostLeaseIsReplacedByAFreshClaim() {
        LeaseKeeper keeper = node(6);
        keeper.tick();
        Lease first = generator.lease();
        // Someone else's claim bumped the generation (as after our lease expired unnoticed).
        jdbc.sql("UPDATE id_workers SET generation = generation + 1 WHERE region = 6 AND worker = :n")
                .param("n", first.node()).update();

        keeper.tick();                                        // renewal refused -> claim another number
        assertThat(generator.lease().node()).isNotEqualTo(first.node());
        assertThat(IdLayout.decode(generator.next(1)[0]).node()).isEqualTo(generator.lease().node());
    }
}
