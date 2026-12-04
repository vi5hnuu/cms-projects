package com.example.shortener.clicks;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.example.shortener.Containers;
import com.example.shortener.Http;
import com.example.shortener.TestClock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Article 288's click pipeline: redirect -> bounded buffer -> Kafka -> aggregator -> per-minute counts. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(Containers.class)
@ActiveProfiles("test")
class ClickPipelineIT {
    @LocalServerPort int port;
    @Autowired TestClock clock;
    @Autowired ClickAggregator aggregator;
    @Autowired JdbcClient db;
    @Autowired JsonMapper json;

    @Test
    void clicksReachThePerMinuteCountsWithBotsApartAndHeadNotCounted() {
        Http http = new Http(port);
        String code = http.createCode("key-42", "{\"long_url\":\"https://example.com/counted\"}");
        String browser = "Mozilla/5.0 (Windows NT 10.0; Win64; x64)";
        for (int i = 0; i < 3; i++) http.get("/" + code, "X-Country", "DE", "User-Agent", browser);
        http.get("/" + code, "X-Country", "FR", "User-Agent", browser);
        http.get("/" + code, "X-Country", "DE", "User-Agent", "Slackbot-LinkExpanding 1.0 (+https://api.slack.com/robots)");
        http.send("HEAD", "/" + code, null, "X-Country", "DE");   // a link checker: not a click
        Instant minute = clock.instant().truncatedTo(java.time.temporal.ChronoUnit.MINUTES);

        await().atMost(Duration.ofSeconds(30)).untilAsserted(() -> {
            JsonNode stats = http.json(http.get("/v1/links/" + code + "/clicks?interval=minute&by=country",
                    "Authorization", "Bearer key-42"));
            Map<String, long[]> byCountry = new HashMap<>();
            stats.get("buckets").forEach(b -> byCountry.put(b.get("country").asString(),
                    new long[] {b.get("clicks").asLong(), b.get("bot_fetches").asLong()}));
            assertThat(byCountry).containsOnlyKeys("DE", "FR");
            assertThat(byCountry.get("DE")).containsExactly(3, 1);
            assertThat(byCountry.get("FR")).containsExactly(1, 0);
            assertThat(stats.get("buckets").get(0).get("start").asString()).isEqualTo(minute.toString());
            // The watermark trails the newest event by the allowed lateness of 5 minutes.
            assertThat(Instant.parse(stats.get("complete_until").asString()))
                    .isBeforeOrEqualTo(clock.instant().minus(Duration.ofMinutes(5)));
        });
    }

    @Test
    void replayedBatchIsNotCountedTwiceEvenWithDifferentBatchBoundaries() {
        int partition = 999;   // not a real partition of the topic: this test feeds the aggregator directly
        Instant at = Instant.parse("2026-11-26T09:01:30Z");
        List<ConsumerRecord<String, String>> first = records(partition, 0, 10, "Qm81xTbe", at);
        aggregator.apply(partition, first);
        aggregator.apply(partition, first);                           // crash before the offset commit: same batch again
        assertThat(count("Qm81xTbe")).isEqualTo(10);

        aggregator.apply(partition, records(partition, 0, 15, "Qm81xTbe", at));   // replay that runs past the old end
        assertThat(count("Qm81xTbe")).isEqualTo(15);                // only offsets 10..14 were new
        db.sql("DELETE FROM applied_offsets WHERE kafka_partition = :p").param("p", partition).update();
    }

    private List<ConsumerRecord<String, String>> records(int partition, long fromOffset, int n, String code, Instant at) {
        List<ConsumerRecord<String, String>> out = new ArrayList<>();
        for (long o = fromOffset; o < fromOffset + n; o++) {
            String value = json.writeValueAsString(new ClickEvent(code, at, "DE", false, "v" + o));
            out.add(new ConsumerRecord<>(ClickBuffer.TOPIC, partition, o, code, value));
        }
        return out;
    }

    private long count(String code) {
        return db.sql("SELECT coalesce(sum(clicks), 0) FROM clicks_by_minute WHERE code = :c")
                .param("c", code).query(Long.class).single();
    }
}
