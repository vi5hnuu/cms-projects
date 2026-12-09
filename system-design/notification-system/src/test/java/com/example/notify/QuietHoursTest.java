package com.example.notify;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** The quiet-hours table of article 294 (rows 1-6, plus practice question 3 as row 7). */
class QuietHoursTest {
    @ParameterizedTest(name = "row {0}: {1} {2}-{3} at {4} -> {5}")
    @CsvSource({
            // row, zone, start, end, planned (UTC), release (UTC)
            "1, Europe/Berlin,   21:00, 07:00, 2026-11-25T20:40:00Z, 2026-11-26T06:00:00Z",  // winter evening
            "2, Europe/Berlin,   21:00, 07:00, 2027-03-27T21:30:00Z, 2027-03-28T05:00:00Z",  // clocks go forward that night
            "3, Europe/Berlin,   21:00, 07:00, 2027-07-01T19:30:00Z, 2027-07-02T05:00:00Z",  // 21:30 summer time: quiet
            "4, America/Chicago, 08:00, 16:00, 2026-11-27T15:00:00Z, 2026-11-27T22:00:00Z",  // window not crossing midnight
            "5, America/Chicago, 08:00, 16:00, 2026-11-27T23:00:00Z, 2026-11-27T23:00:00Z",  // evening: not quiet
            "6, Europe/Berlin,   23:00, 02:30, 2027-03-27T23:30:00Z, 2027-03-28T01:30:00Z",  // 02:30 doesn't exist: 03:30
            "7, America/Chicago, 22:00, 06:30, 2027-03-14T04:00:00Z, 2027-03-14T11:30:00Z",  // US clocks go forward
    })
    void releasesAtTheLocalEndOfTheWindowForThatNight(int row, String zone, String start, String end,
                                                      String planned, String release) {
        assertThat(QuietHours.releaseAt(Instant.parse(planned), ZoneId.of(zone), LocalTime.parse(start), LocalTime.parse(end)))
                .isEqualTo(Instant.parse(release));
    }
}
