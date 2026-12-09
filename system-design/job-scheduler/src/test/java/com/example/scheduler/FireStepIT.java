package com.example.scheduler;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.example.scheduler.MissedPolicy.Missed;
import java.time.Instant;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.support.TransactionTemplate;

/** Article 359's fire step: one run per occurrence, a stable run ID, nothing lost or doubled by a crash. */
class FireStepIT extends IntegrationTest {
    static final ZoneId UTC = ZoneId.of("UTC");
    @Autowired TransactionTemplate tx;

    long pullSchedule(String cron, Instant firstFire, Missed missed) {
        return schedules.create(cron, UTC, null, "reports", "{}", missed, firstFire);
    }

    Instant nextFireAt(long id) {
        return db.sql("SELECT next_fire_at FROM schedules WHERE id = ?").param(id)
            .query(java.sql.Timestamp.class).optional().map(java.sql.Timestamp::toInstant).orElse(null);
    }

    @Test
    void eachDueOccurrenceFiresOnceAndASecondPassFiresNothing() {
        Instant now = dbNow();
        Instant hour = now.truncatedTo(ChronoUnit.HOURS);
        long once = pullSchedule(null, now.minusSeconds(30).truncatedTo(ChronoUnit.SECONDS), Missed.LATEST);
        long hourly = pullSchedule("0 * * * *", hour.minus(2, ChronoUnit.HOURS), Missed.LATEST);  // timer was down
        long future = pullSchedule(null, now.plusSeconds(3600), Missed.LATEST);

        List<String> first = fireAllShards();
        assertThat(first).containsExactlyInAnyOrder(
            once + "@" + now.minusSeconds(30).truncatedTo(ChronoUnit.SECONDS),
            hourly + "@" + hour);                              // latest: one run for the current hour, two missed
        assertThat(fireAllShards()).isEmpty();                 // same instant again: nothing

        assertThat(nextFireAt(once)).isNull();                 // one-time schedule is done
        assertThat(nextFireAt(hourly)).isEqualTo(hour.plus(1, ChronoUnit.HOURS));
        assertThat(nextFireAt(future)).isAfter(now);
        assertThat(db.sql("SELECT count(*) FROM runs").query(Long.class).single()).isEqualTo(2);
    }

    @Test
    void missedAllCatchesUpEveryOccurrenceOldestFirst() {
        Instant hour = dbNow().truncatedTo(ChronoUnit.HOURS);
        long hourly = pullSchedule("0 * * * *", hour.minus(2, ChronoUnit.HOURS), Missed.ALL);
        assertThat(fireAllShards()).containsExactly(
            hourly + "@" + hour.minus(2, ChronoUnit.HOURS), hourly + "@" + hour.minus(1, ChronoUnit.HOURS), hourly + "@" + hour);
    }

    @Test
    void aTimerThatCrashesBeforeCommitLosesNothingAndTheNextPassRepeatsTheSameRunIds() {
        Instant due = dbNow().minusSeconds(5).truncatedTo(ChronoUnit.SECONDS);
        long a = pullSchedule(null, due, Missed.LATEST);
        long b = pullSchedule("0 * * * *", due.truncatedTo(ChronoUnit.HOURS), Missed.LATEST);

        List<String> beforeCrash = new ArrayList<>();
        assertThatThrownBy(() -> tx.executeWithoutResult(status -> {
            beforeCrash.addAll(fireAllShards());               // runs inserted, schedules advanced ...
            throw new IllegalStateException("timer killed before commit");  // ... and rolled back
        })).hasMessageContaining("killed");

        assertThat(beforeCrash).hasSize(2);
        assertThat(db.sql("SELECT count(*) FROM runs").query(Long.class).single()).isZero();
        assertThat(nextFireAt(a)).isEqualTo(due);              // nothing advanced: the occurrences are not lost
        assertThat(fireAllShards()).containsExactlyInAnyOrderElementsOf(beforeCrash);  // same IDs, not new ones
        assertThat(nextFireAt(b)).isAfter(due);
    }

    @Test
    void aRepeatedOccurrenceIsDroppedByItsRunId() {
        Instant due = dbNow().minusSeconds(5).truncatedTo(ChronoUnit.SECONDS);
        long id = pullSchedule(null, due, Missed.LATEST);
        String runId = fireAllShards().getFirst();
        // Fire the same occurrence again, as a stale owner or a duplicated message would.
        db.sql("UPDATE schedules SET state = 'active', next_fire_at = ? WHERE id = ?").params(java.sql.Timestamp.from(due), id).update();
        assertThat(fireAllShards()).containsExactly(runId);
        assertThat(db.sql("SELECT count(*) FROM runs WHERE run_id = ?").param(runId).query(Long.class).single()).isEqualTo(1);
    }

    @Test
    void concurrentFireStepsOnTheSameShardsNeverFireAnOccurrenceTwice() throws Exception {
        Instant due = dbNow().minusSeconds(5).truncatedTo(ChronoUnit.SECONDS);
        for (int i = 0; i < 400; i++) {
            pullSchedule(null, due, Missed.LATEST);
        }
        for (int shard = 0; shard < Schedules.SHARDS; shard++) {
            leases.tryAcquire(shard, "test-timer");
        }
        // Four threads fire all shards at once (an owner overlapping a hand-over, or two pollers): SKIP LOCKED
        // gives each transaction different rows.
        Callable<List<String>> worker = this::fireAllShards;
        List<String> all = new ArrayList<>();
        try (var pool = Executors.newFixedThreadPool(4)) {
            List<Future<List<String>>> results = pool.invokeAll(List.of(worker, worker, worker, worker));
            for (Future<List<String>> f : results) {
                all.addAll(f.get());
            }
        }
        assertThat(all).hasSize(400);
        assertThat(new HashSet<>(all)).hasSize(400);
        assertThat(db.sql("SELECT count(*) FROM runs").query(Long.class).single()).isEqualTo(400);
    }
}
