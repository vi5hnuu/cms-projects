package com.example.crawler;

import com.example.crawler.crawl.CrawlLoop;
import com.example.crawler.crawl.UrlRepository;
import com.example.crawler.frontier.Frontier;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.stream.Stream;

/**
 * Runs the crawl in virtual time: fetch everything that may be fetched now, then jump the clock to the next
 * moment something becomes possible (a host's clock or a URL's due time). Fetches are real HTTP requests to
 * the synthetic web; only the waiting is skipped.
 */
public final class CrawlDriver {
    private final CrawlLoop loop;
    private final Frontier frontier;
    private final UrlRepository urls;
    private final TestClock clock;

    public CrawlDriver(CrawlLoop loop, Frontier frontier, UrlRepository urls, TestClock clock) {
        this.loop = loop;
        this.frontier = frontier;
        this.urls = urls;
        this.clock = clock;
    }

    /** Crawls until nothing more can happen before {@code clock + horizon}; returns the number of fetch turns. */
    public int crawlFor(Duration horizon) {
        Instant limit = clock.instant().plus(horizon);
        int turns = 0;
        for (int round = 0; round < 100_000; round++) {
            turns += loop.runReady();
            Optional<Instant> next = Stream.of(frontier.nextWakeAt(), urls.nextDue())
                .flatMap(Optional::stream).min(Instant::compareTo);
            if (next.isEmpty() || next.get().isAfter(limit)) {
                clock.set(limit);
                return turns;
            }
            if (next.get().isAfter(clock.instant())) clock.set(next.get());
        }
        throw new IllegalStateException("crawl did not settle");
    }
}
