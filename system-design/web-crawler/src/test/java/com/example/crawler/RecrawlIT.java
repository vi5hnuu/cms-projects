package com.example.crawler;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.crawler.SyntheticWeb.Hit;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/** Refetching: conditional GETs, intervals that follow how often a page changes, sitemap lastmod hints, the refetch API. */
class RecrawlIT extends ItBase {
    static final String STORM = "http://news.example.com/world/storm-update";

    List<Hit> stormHits() {
        return web.log("news.example.com").stream().filter(h -> h.target().equals("/world/storm-update")).toList();
    }

    @Test
    void anUnchangedPageCostsA304AndIsVisitedLessOftenAChangedOneMoreOften() {
        seed("http://news.example.com/");
        driver.crawlFor(Duration.ofHours(2));
        assertThat(urlRecord(STORM).get("revisit_seconds").asLong()).isEqualTo(Duration.ofDays(1).toSeconds());

        driver.crawlFor(Duration.ofDays(1));                                   // due again after a day
        Hit second = stormHits().get(1);
        assertThat(second.ifNoneMatch()).isEqualTo("\"storm-v1\"");
        assertThat(second.status()).isEqualTo(304);
        JsonNode rec = urlRecord(STORM);
        assertThat(rec.get("state").asString()).isEqualTo("not_modified");
        assertThat(rec.get("revisit_seconds").asLong()).isEqualTo(Duration.ofDays(2).toSeconds());

        // The page changes and the sitemap says so: the hourly sitemap fetch makes it due at once.
        web.bump("news.example.com", "/world/storm-update", clock.instant().toString());
        driver.crawlFor(Duration.ofHours(2));
        assertThat(stormHits()).hasSize(3);
        assertThat(stormHits().get(2).status()).isEqualTo(200);
        JsonNode changed = events().stream().filter(e -> e.get("url").asString().equals(STORM)).toList().getLast();
        assertThat(changed.get("changed").asBoolean()).isTrue();
        rec = urlRecord(STORM);
        assertThat(rec.get("changes").asInt()).isEqualTo(1);
        assertThat(rec.get("revisit_seconds").asLong()).isEqualTo(Duration.ofDays(1).toSeconds());   // halved
    }

    @Test
    void theRefetchApiJumpsTheScheduleButNotPoliteness() {
        seed("http://news.example.com/");
        driver.crawlFor(Duration.ofHours(2));
        long before = web.log("news.example.com").stream().filter(h -> h.target().equals("/archive/2019/05")).count();
        assertThat(before).isEqualTo(1);

        JsonNode r = json(call("POST", "/v1/refetch", "{\"urls\":[\"http://news.example.com/archive/2019/05\",\"http://nowhere.example/\"]}"));
        assertThat(r.get(0).get("result").asString()).isEqualTo("queued");
        assertThat(r.get(1).get("result").asString()).isEqualTo("unknown");
        int seen = web.log("news.example.com").size();
        driver.crawlFor(Duration.ofMinutes(1));
        List<String> after = targets("news.example.com").subList(seen, targets("news.example.com").size());
        assertThat(after).contains("/archive/2019/05").allMatch(t -> t.equals("/archive/2019/05") || t.equals("/sitemap.xml"));
        assertThat(urlRecord("http://news.example.com/archive/2019/05").get("fetches").asInt()).isEqualTo(2);
        List<JsonNode> ev = events("news.example.com");
        int i = ev.size() - 1;
        while (!ev.get(i).get("url").asString().endsWith("/archive/2019/05")) i--;
        assertThat(Duration.between(at(ev.get(i - 1)), at(ev.get(i)))).isGreaterThanOrEqualTo(Duration.ofSeconds(3));   // the host's clock still applies
    }
}
