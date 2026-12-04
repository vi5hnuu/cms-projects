package com.example.crawler;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Traps can generate endless URLs, but not spend more than their host's budget; shape limits stop path loops. */
class TrapsIT extends ItBase {

    @Test
    void anEndlessCalendarStopsAtTheHostsUrlBudget() {
        seed("http://calendar.example.org/events?month=2026-12");
        driver.crawlFor(Duration.ofDays(1));

        List<String> calendar = targets("calendar.example.org");
        assertThat(calendar).filteredOn(t -> t.startsWith("/events")).hasSize(25);       // host-url-budget in the tests
        assertThat(calendar).contains("/events?month=2028-12").doesNotContain("/events?month=2029-01");
        assertThat(host("calendar.example.org").get("url_count").asInt()).isEqualTo(25);
        assertThat(frontier.size()).isZero();                                             // the crawl came to rest
    }

    @Test
    void aRelativeLinkLoopIsCutByTheRepeatedSegmentRule() {
        seed("http://docs.example.com/loop/");
        driver.crawlFor(Duration.ofHours(1));
        assertThat(targets("docs.example.com")).contains("/loop/", "/loop/a/b/", "/loop/a/b/a/b/")
            .doesNotContain("/loop/a/b/a/b/a/b/");
    }

    @Test
    void anEndlessRedirectChainIsFollowedFiveTimesThenDropped() {
        seed("http://docs.example.com/hop/1");
        driver.crawlFor(Duration.ofHours(1));
        assertThat(targets("docs.example.com")).containsExactly("/robots.txt", "/hop/1", "/hop/2", "/hop/3", "/hop/4", "/hop/5", "/hop/6");
        assertThat(urlRecord("http://docs.example.com/hop/1").get("state").asString()).isEqualTo("error");
    }
}
