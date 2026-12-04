package com.example.crawler;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/**
 * Politeness on the virtual clock: the gaps between requests to one host, as recorded in the pages.fetched
 * events, follow Crawl-delay, the tenfold rule after slow answers, and Retry-After.
 * (PolitenessRealTimeIT checks the same from the synthetic web's side, in real time and with parallel fetches.)
 */
class PolitenessIT extends ItBase {

    static Duration smallestGap(List<JsonNode> events) {
        Duration min = Duration.ofDays(365);
        for (int i = 1; i < events.size(); i++) {
            Duration gap = Duration.between(at(events.get(i - 1)), at(events.get(i)));
            if (gap.compareTo(min) < 0) min = gap;
        }
        return min;
    }

    @Test
    void crawlDelayIsACeilingOnOurRate() {
        seed("http://news.example.com/");
        driver.crawlFor(Duration.ofHours(1));
        List<JsonNode> news = events("news.example.com");
        assertThat(news).hasSizeGreaterThan(5);
        assertThat(smallestGap(news)).isGreaterThanOrEqualTo(Duration.ofSeconds(3));    // Crawl-delay: 3
        assertThat(host("news.example.com").get("delay_ms").asLong()).isEqualTo(3000);
    }

    @Test
    void healthyFastHostsSpeedUpButNeverBelowTheFloor() {
        seed("http://calendar.example.org/events?month=2026-12");
        driver.crawlFor(Duration.ofHours(1));
        List<JsonNode> cal = events("calendar.example.org");
        assertThat(smallestGap(cal)).isGreaterThanOrEqualTo(Duration.ofMillis(500));
        assertThat(Duration.between(at(cal.get(0)), at(cal.get(1)))).isEqualTo(Duration.ofSeconds(2));    // the default
        assertThat(host("calendar.example.org").get("delay_ms").asLong()).isLessThan(2000);              // it adapted
    }

    @Test
    void slowAnswersAndRetryAfterSlowTheHostDown() {
        seed("http://slow.example.net/");
        driver.crawlFor(Duration.ofHours(1));
        List<JsonNode> slow = events("slow.example.net");
        // 1.2 s answers: the next request waits at least 10 x the download time
        assertThat(smallestGap(slow)).isGreaterThanOrEqualTo(Duration.ofSeconds(12));
        // /busy answers 503 with Retry-After: 120; nothing goes to the host for those 120 s, and the URL is tried 3 times
        List<JsonNode> busy = slow.stream().filter(e -> e.get("url").asString().endsWith("/busy")).toList();
        assertThat(busy).hasSize(3).allSatisfy(e -> assertThat(e.get("status").asInt()).isEqualTo(503));
        for (JsonNode b : busy.subList(0, 2)) {
            Instant t = at(b);
            JsonNode after = slow.get(slow.indexOf(b) + 1);
            assertThat(Duration.between(t, at(after))).isGreaterThanOrEqualTo(Duration.ofSeconds(120));
        }
        assertThat(urlRecord("http://slow.example.net/busy").get("state").asString()).isEqualTo("error");
        assertThat(host("slow.example.net").get("delay_ms").asLong()).isGreaterThanOrEqualTo(12_000);
    }
}
