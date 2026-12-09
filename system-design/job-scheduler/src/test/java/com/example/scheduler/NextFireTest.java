package com.example.scheduler;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** The DST rule of article 360 (deep dive 7) on the 2027 Berlin nights: 28 March (02:00 -> 03:00), 31 October (03:00 -> 02:00). */
class NextFireTest {
    static final ZoneId BERLIN = ZoneId.of("Europe/Berlin");
    final NextFire nextFire = new NextFire();

    List<Instant> occurrences(String cron, String fromUtc, int n) {
        List<Instant> out = new ArrayList<>();
        Instant t = Instant.parse(fromUtc);
        while (out.size() < n) {
            out.add(t = nextFire.next(cron, BERLIN, t));
        }
        return out;
    }

    @Test
    void fixedHourInTheSpringGapMovesForwardByTheGap() {
        // 02:30 doesn't exist on 28 March: it fires at 03:30 CEST = 01:30 UTC, 24 h after the day before.
        assertThat(occurrences("30 2 * * *", "2027-03-26T12:00:00Z", 3)).containsExactly(
            Instant.parse("2027-03-27T01:30:00Z"),     // 02:30 CET
            Instant.parse("2027-03-28T01:30:00Z"),     // 03:30 CEST (the gap rule)
            Instant.parse("2027-03-29T00:30:00Z"));    // 02:30 CEST
    }

    @Test
    void fixedHourInTheAutumnRepeatFiresOnceAtTheFirstInstance() {
        // 02:30 happens twice on 31 October: 00:30 UTC (CEST) and 01:30 UTC (CET). Only the first fires.
        assertThat(occurrences("30 2 * * *", "2027-10-30T12:00:00Z", 3)).containsExactly(
            Instant.parse("2027-10-31T00:30:00Z"),
            Instant.parse("2027-11-01T01:30:00Z"),
            Instant.parse("2027-11-02T01:30:00Z"));
    }

    @Test
    void practiceQuestionFiveTwoOClockDaily() {
        // 360's practice question 5: 0 2 * * * fires 01:00 UTC on 28 March, 00:00 UTC on 31 October, then 25 h later.
        assertThat(nextFire.next("0 2 * * *", BERLIN, Instant.parse("2027-03-27T12:00:00Z")))
            .isEqualTo(Instant.parse("2027-03-28T01:00:00Z"));
        List<Instant> autumn = occurrences("0 2 * * *", "2027-10-30T12:00:00Z", 2);
        assertThat(autumn).containsExactly(Instant.parse("2027-10-31T00:00:00Z"), Instant.parse("2027-11-01T01:00:00Z"));
        assertThat(Duration.between(autumn.get(0), autumn.get(1))).isEqualTo(Duration.ofHours(25));
    }

    @Test
    void hourlyFiresEveryRealHourInSpringAndBothTwoOClocksInAutumn() {
        assertThat(occurrences("0 * * * *", "2027-03-27T23:30:00Z", 3)).containsExactly(
            Instant.parse("2027-03-28T00:00:00Z"),     // 01:00 CET
            Instant.parse("2027-03-28T01:00:00Z"),     // 03:00 CEST: 02:00 doesn't exist, nothing fires twice
            Instant.parse("2027-03-28T02:00:00Z"));
        assertThat(occurrences("0 * * * *", "2027-10-30T23:30:00Z", 3)).containsExactly(
            Instant.parse("2027-10-31T00:00:00Z"),     // 02:00 CEST
            Instant.parse("2027-10-31T01:00:00Z"),     // 02:00 CET, the repeat
            Instant.parse("2027-10-31T02:00:00Z"));    // 03:00 CET
    }

    @Test
    void stepScheduleInTheRepeatedHourKeepsItsRhythm() {
        assertThat(occurrences("*/30 * * * *", "2027-10-30T23:45:00Z", 4)).containsExactly(
            Instant.parse("2027-10-31T00:00:00Z"), Instant.parse("2027-10-31T00:30:00Z"),   // 02:00, 02:30 CEST
            Instant.parse("2027-10-31T01:00:00Z"), Instant.parse("2027-10-31T01:30:00Z"));  // 02:00, 02:30 CET
    }
}
