package com.example.scheduler;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.example.scheduler.MissedPolicy.Missed;
import java.time.Instant;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import org.junit.jupiter.api.Test;

/** Article 360, deep dive 1: one owner per shard, and a frozen ex-owner can't fire with its old token. */
class ShardLeaseIT extends IntegrationTest {

    @Test
    void aLiveLeaseCannotBeTakenAndEveryNewOwnerGetsALargerToken() {
        long t1 = leases.tryAcquire(3, "timer-a").orElseThrow();
        assertThat(leases.tryAcquire(3, "timer-b")).isEmpty();
        assertThat(leases.renew(3, t1)).isTrue();

        db.sql("UPDATE shard_leases SET expires_at = now() - interval '1 second' WHERE shard = 3").update();
        long t2 = leases.tryAcquire(3, "timer-b").orElseThrow();
        assertThat(t2).isGreaterThan(t1);
        assertThat(leases.renew(3, t1)).isFalse();             // the old owner can't renew any more
    }

    @Test
    void aFrozenOwnerThatWakesUpAfterATakeoverIsFencedAndChangesNothing() {
        Instant due = dbNow().minusSeconds(5).truncatedTo(ChronoUnit.SECONDS);
        long id = schedules.create(null, ZoneId.of("UTC"), null, "reports", "{}", Missed.LATEST, due);
        int shard = shardOf(id);

        long oldToken = leases.tryAcquire(shard, "timer-a").orElseThrow();
        // timer-a freezes for longer than its 10 s lease: by the database's clock, the lease is over.
        db.sql("UPDATE shard_leases SET expires_at = now() - interval '1 second' WHERE shard = ?").param(shard).update();
        long newToken = leases.tryAcquire(shard, "timer-b").orElseThrow();

        assertThatThrownBy(() -> fireStep.fire(shard, oldToken)).isInstanceOf(StaleLeaseException.class);
        assertThat(db.sql("SELECT count(*) FROM runs").query(Long.class).single()).isZero();

        assertThat(fireStep.fire(shard, newToken)).containsExactly(id + "@" + due);
    }
}
