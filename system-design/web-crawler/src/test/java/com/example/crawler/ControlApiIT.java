package com.example.crawler;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/** Article 289's control API: seeds, host policy (block, rate cap), host state, the pages.fetched log. */
class ControlApiIT extends ItBase {

    @Test
    void seedsGoThroughTheSameChecksAsLinks() {
        JsonNode r = seed("http://blog.example.org/", "HTTP://Blog.Example.org:80/#top", "mailto:hi@example.org",
            "http://blog.example.org/menu.pdf");
        assertThat(r.valueStream().map(n -> n.get("result").asString()).toList())
            .containsExactly("admitted", "known", "invalid", "filtered");
    }

    @Test
    void hostStateShowsRobotsDelayAndQueue() {
        seed("http://blog.example.org/");
        driver.crawlFor(Duration.ofMinutes(1));
        JsonNode h = host("blog.example.org");
        assertThat(h.get("robots").get("status").asInt()).isEqualTo(200);
        assertThat(h.get("robots").get("body").asString()).contains("User-agent: ExampleCrawler");
        assertThat(h.get("url_count").asInt()).isGreaterThan(5);
        assertThat(h.get("error_streak").asInt()).isZero();
        assertThat(call("GET", "/v1/hosts/unknown.example", null).statusCode()).isEqualTo(404);
    }

    @Test
    void aBlockedHostGetsNoMoreRequests() {
        seed("http://calendar.example.org/events?month=2026-12");
        driver.crawlFor(Duration.ofSeconds(10));
        int before = targets("calendar.example.org").size();
        assertThat(before).isBetween(3, 10);

        JsonNode h = json(call("PUT", "/v1/hosts/calendar.example.org/policy", "{\"blocked\":true}"));
        assertThat(h.get("blocked").asBoolean()).isTrue();
        driver.crawlFor(Duration.ofDays(1));
        assertThat(targets("calendar.example.org")).hasSize(before);
    }

    @Test
    void aRateCapSlowsTheHostToIt() {
        call("PUT", "/v1/hosts/blog.example.org/policy", "{\"max_rate_per_s\":0.2}");
        seed("http://blog.example.org/");
        driver.crawlFor(Duration.ofHours(1));
        var blog = events("blog.example.org");
        assertThat(blog).hasSizeGreaterThan(3);
        assertThat(PolitenessIT.smallestGap(blog)).isGreaterThanOrEqualTo(Duration.ofSeconds(5));
    }

    @Test
    void eventsCarryTheWarcPointer() {
        seed("http://docs.example.com/guide/install");
        driver.crawlFor(Duration.ofMinutes(1));
        JsonNode e = event("http://docs.example.com/guide/install");
        assertThat(e.get("status").asInt()).isEqualTo(200);
        assertThat(e.get("content_sha256").asString()).hasSize(64);
        assertThat(e.get("changed").asBoolean()).isFalse();
        assertThat(e.get("warc").get("file").asString()).endsWith(".warc.gz");
        assertThat(e.get("warc").get("length").asLong()).isPositive();
        assertThat(e.get("outlinks").asInt()).isZero();
    }
}
