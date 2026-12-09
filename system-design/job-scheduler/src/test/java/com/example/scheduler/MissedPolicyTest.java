package com.example.scheduler;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.scheduler.MissedPolicy.Missed;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Article 360's table: hourly schedule 102, its shard down from 07:30 to 10:20. */
class MissedPolicyTest {
    static final ZoneId UTC = ZoneId.of("UTC");
    final NextFire nextFire = new NextFire();
    final MissedPolicy policy = new MissedPolicy(nextFire);

    static DueSchedule hourly(Missed missed, String nextFireAt, String now) {
        return new DueSchedule(102, "0 * * * *", UTC, Instant.parse(nextFireAt), missed, Instant.parse(now));
    }

    static List<String> ids(List<Occurrence> os) {
        return os.stream().map(Occurrence::runId).toList();
    }

    @Test
    void latestRunsOnlyTheMostRecentOccurrence() {
        DueSchedule d = hourly(Missed.LATEST, "2027-03-01T08:00:00Z", "2027-03-01T10:20:00Z");
        assertThat(ids(policy.occurrencesToRun(d))).containsExactly("102@2027-03-01T10:00:00Z");
        assertThat(nextFire.after(d)).isEqualTo(Instant.parse("2027-03-01T11:00:00Z"));
    }

    @Test
    void allRunsEveryMissedOccurrenceOldestFirst() {
        DueSchedule d = hourly(Missed.ALL, "2027-03-01T08:00:00Z", "2027-03-01T10:20:00Z");
        assertThat(ids(policy.occurrencesToRun(d))).containsExactly(
            "102@2027-03-01T08:00:00Z", "102@2027-03-01T09:00:00Z", "102@2027-03-01T10:00:00Z");
    }

    @Test
    void noneRunsNothingLateButStillRunsAnOccurrenceFoundWithinSixtySeconds() {
        assertThat(policy.occurrencesToRun(hourly(Missed.NONE, "2027-03-01T08:00:00Z", "2027-03-01T10:20:00Z"))).isEmpty();
        // Practice question 4: back at 13:00:30, the 13:00 occurrence isn't missed.
        assertThat(ids(policy.occurrencesToRun(hourly(Missed.NONE, "2027-03-01T13:00:00Z", "2027-03-01T13:00:30Z"))))
            .containsExactly("102@2027-03-01T13:00:00Z");
    }

    @Test
    void allIsCappedAtOneThousandCatchUpRuns() {
        DueSchedule everyMinute = new DueSchedule(7, "* * * * *", UTC, Instant.parse("2027-03-01T00:00:00Z"),
            Missed.ALL, Instant.parse("2027-03-03T00:00:00Z"));       // two days = 2,881 occurrences due
        List<Occurrence> runs = policy.occurrencesToRun(everyMinute);
        assertThat(runs).hasSize(MissedPolicy.MAX_CATCH_UP);
        assertThat(runs.getFirst().runId()).isEqualTo("7@2027-03-01T00:00:00Z");
    }

    @Test
    void oneTimeScheduleFiresOnceAndHasNoNextOccurrence() {
        DueSchedule once = new DueSchedule(101, null, UTC, Instant.parse("2027-03-01T09:59:30Z"), Missed.LATEST,
            Instant.parse("2027-03-01T10:00:00Z"));
        assertThat(ids(policy.occurrencesToRun(once))).containsExactly("101@2027-03-01T09:59:30Z");
        assertThat(nextFire.after(once)).isNull();
    }
}
