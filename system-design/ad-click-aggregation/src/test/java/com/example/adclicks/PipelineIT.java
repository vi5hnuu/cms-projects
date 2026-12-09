package com.example.adclicks;

import static com.example.adclicks.Clicks.at;
import static com.example.adclicks.Clicks.click;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Article 330's day, end to end: HTTP -> clicks.raw -> aggregator -> click_minute.updates -> sink, archiver
 * -> clicks_raw, then the daily close and adjustments.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(Containers.class)
class PipelineIT {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private final HttpClient http = HttpClient.newHttpClient();

    @LocalServerPort int port;
    @Autowired JdbcClient db;

    @Test
    void streamCountsAreProvisionalTheCloseMakesThemMatchTheRecount() throws Exception {
        post(click("c01", "i1", 5520931, "18:12:05"));
        post(click("c02", "i2", 5520931, "18:12:40"));
        post(click("c03", "i3", 5520931, "18:12:58"));
        post(click("c03", "i3", 5520931, "18:12:58"));      // resent copy from a spool: same click ID
        post(click("c04", "i3", 5520931, "18:12:59"));      // double tap: invalid "duplicate"
        post(click("c06", "i5", 6100417, "18:12:30"));
        post(click("c05", "i4", 5520931, "18:13:10"));      // stream time 18:13:10
        post(click("c09", "i8", 5520931, "18:12:20"));      // 50 s late, within the grace: corrects 18:12
        post(click("c10", "i9", 6100417, "18:20:00"));      // stream time 18:20: minutes up to 18:17 closed
        post(click("c07", "i6", 6100417, "18:13:20"));      // too late for the stream, but archived
        post(click("c11", "i10", 6100417, "18:20:30"));

        await().atMost(Duration.ofSeconds(60)).untilAsserted(() ->
                assertThat(row(6100417, "18:20")).contains(List.of(2L, 0L, 480_000L)));
        assertThat(row(5520931, "18:12")).contains(List.of(4L, 1L, 720_000L));
        assertThat(row(5520931, "18:13")).contains(List.of(1L, 0L, 180_000L));
        assertThat(row(6100417, "18:12")).contains(List.of(1L, 0L, 240_000L));
        assertThat(row(6100417, "18:13")).isEmpty();                            // c07 was dropped

        JsonNode closed = JSON.readTree(send("POST", "/days/2026-11-26/close", null).body());
        assertThat(closed.get("streamClicks").asLong()).isEqualTo(8);
        assertThat(closed.get("finalClicks").asLong()).isEqualTo(9);          // + c07 from the archive
        assertThat(closed.get("streamInvalid").asLong()).isEqualTo(1);
        assertThat(closed.get("finalInvalid").asLong()).isEqualTo(1);
        assertThat(closed.get("differingRows").asInt()).isEqualTo(1);
        assertThat(row(6100417, "18:13")).contains(List.of(1L, 0L, 240_000L));
        assertThat(row(5520931, "18:12")).contains(List.of(4L, 1L, 720_000L));

        // Closing again changes nothing and returns the recorded result.
        assertThat(JSON.readTree(send("POST", "/days/2026-11-26/close", null).body())).isEqualTo(closed);

        // A click of the closed day arriving after the cutoff becomes an adjustment, once.
        post(click("c08", "i7", 6100417, "18:13:45"));
        assertThat(JSON.readTree(send("POST", "/days/2026-11-26/adjustments", null).body()).get("inserted").asInt())
                .isEqualTo(1);
        assertThat(JSON.readTree(send("POST", "/days/2026-11-26/adjustments", null).body()).get("inserted").asInt())
                .isEqualTo(0);
        assertThat(db.sql("SELECT adjustment_id || ' ' || spend_micros FROM adjustments").query(String.class).list())
                .containsExactly("late:c08 240000");
        assertThat(row(6100417, "18:13")).contains(List.of(1L, 0L, 240_000L));   // the final day is untouched
    }

    private Optional<List<Long>> row(long adId, String hhmm) {
        return db.sql("SELECT clicks, invalid_clicks, spend_micros FROM click_minute WHERE ad_id = ? AND minute = ?")
                .params(adId, java.sql.Timestamp.from(at(hhmm + ":00")))
                .query((rs, n) -> List.of(rs.getLong(1), rs.getLong(2), rs.getLong(3))).optional();
    }

    private void post(Click c) throws Exception {
        HttpResponse<String> response = send("POST", "/clicks", JSON.writeValueAsString(c));
        assertThat(response.statusCode()).isEqualTo(202);
    }

    private HttpResponse<String> send(String method, String path, String body) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
        if (body != null) b.header("Content-Type", "application/json");
        HttpResponse<String> response = http.send(b.build(), HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).as(response.body()).isLessThan(300);
        return response;
    }
}
