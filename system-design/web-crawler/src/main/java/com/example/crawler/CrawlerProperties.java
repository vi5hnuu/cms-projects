package com.example.crawler;

import com.example.crawler.frontier.Politeness;
import java.nio.file.Path;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** Every knob of the crawler, bound from the {@code crawler.*} keys in application.yml. */
@ConfigurationProperties("crawler")
public record CrawlerProperties(
        boolean autostart,              // false in tests: they drive the crawl step by step with a test clock
        Path dataDir,                   // WARC files go to dataDir/warc
        int fetchSlots,                 // fetches in flight across all hosts (never more than one per host)
        String httpProxy,               // host:port; tests send every request through the synthetic web this way
        Politeness.Settings politeness,
        Duration robotsTtl,             // cache robots.txt at most this long (RFC 9309: 24 h)
        Duration robotsRetry,           // retry an unreachable robots.txt after this
        int hostUrlBudget,              // at most this many URLs per host: the main defense against traps
        int maxDepth,                   // links followed from a seed
        int maxUrlLength,
        int maxPathSegments,
        Revisit revisit,
        int nearDuplicateBits,          // SimHash distance at or below which a page is a near-duplicate
        int frontierCapacity,           // URLs held in memory; the rest wait in PostgreSQL
        Duration loaderInterval) {

    public record Revisit(Duration initial, Duration min, Duration max, Duration sitemap) {}
}
