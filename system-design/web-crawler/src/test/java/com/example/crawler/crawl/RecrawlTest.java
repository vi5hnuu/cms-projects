package com.example.crawler.crawl;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.crawler.CrawlerProperties;
import java.time.Duration;
import org.junit.jupiter.api.Test;

class RecrawlTest {
    final Recrawl recrawl = new Recrawl(new CrawlerProperties.Revisit(Duration.ofDays(1), Duration.ofHours(1),
        Duration.ofDays(30), Duration.ofHours(1)));

    @Test
    void changedHalvesUnchangedDoublesWithinBounds() {
        assertThat(recrawl.next(Duration.ofDays(1), true)).isEqualTo(Duration.ofHours(12));
        assertThat(recrawl.next(Duration.ofDays(1), false)).isEqualTo(Duration.ofDays(2));
        assertThat(recrawl.next(Duration.ofMinutes(90), true)).isEqualTo(Duration.ofHours(1));
        assertThat(recrawl.next(Duration.ofDays(20), false)).isEqualTo(Duration.ofDays(30));
    }

    @Test
    void aPageThatChangesEveryFewHoursEndsUpVisitedEveryFewHours() {
        Duration d = recrawl.first();
        for (int i = 0; i < 10; i++) d = recrawl.next(d, d.compareTo(Duration.ofHours(4)) > 0);   // changes every 4 h
        assertThat(d).isBetween(Duration.ofHours(2), Duration.ofHours(8));
    }
}
