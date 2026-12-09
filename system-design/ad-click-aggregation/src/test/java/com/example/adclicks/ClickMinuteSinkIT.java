package com.example.adclicks;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;

/** The sink's version rule (article 330, deep dive 8), on its own days and ad so it never meets PipelineIT's rows. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(Containers.class)
class ClickMinuteSinkIT {
    private static final MinuteKey KEY = new MinuteKey(7000001, "NP", "phone");

    @Autowired ClickMinuteSink sink;
    @Autowired JdbcClient db;

    @Test
    void newerOffsetReplacesTheRowReplaysAndOlderOffsetsChangeNothing() {
        Instant minute = Instant.parse("2026-11-20T10:00:00Z");
        assertThat(sink.write(KEY, minute, new MinuteCounts(4, 1, 720_000), 100)).isTrue();
        assertThat(sink.write(KEY, minute, new MinuteCounts(4, 1, 720_000), 100)).isFalse();  // re-read after a restart
        assertThat(sink.write(KEY, minute, new MinuteCounts(3, 1, 540_000), 90)).isFalse();   // older state: no regression
        assertThat(clicks(minute)).isEqualTo(4);
        assertThat(sink.write(KEY, minute, new MinuteCounts(5, 1, 900_000), 101)).isTrue();   // a correction
        assertThat(clicks(minute)).isEqualTo(5);
    }

    @Test
    void closedDayIsNeverWritten() {
        db.sql("""
                INSERT INTO day_close (day, stream_clicks, final_clicks, stream_invalid, final_invalid, differing_rows, closed_at)
                VALUES (?, 0, 0, 0, 0, 0, now())""").param(LocalDate.parse("2026-11-19")).update();
        Instant minute = Instant.parse("2026-11-19T23:59:00Z");
        assertThat(sink.write(KEY, minute, new MinuteCounts(1, 0, 180_000), 5)).isFalse();
        assertThat(db.sql("SELECT count(*) FROM click_minute WHERE minute = ?").param(Timestamp.from(minute))
                .query(Long.class).single()).isZero();
    }

    private long clicks(Instant minute) {
        return db.sql("SELECT clicks FROM click_minute WHERE ad_id = ? AND minute = ?")
                .params(KEY.adId(), Timestamp.from(minute)).query(Long.class).single();
    }
}
