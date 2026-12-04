package com.example.crawler;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.crawler.SyntheticWeb.Hit;
import com.example.crawler.content.PageParser;
import com.example.crawler.crawl.CrawlLoop;
import com.example.crawler.fetch.FetchResult;
import com.example.crawler.fetch.FetchResults;
import com.example.crawler.fetch.Fetcher;
import com.example.crawler.frontier.Frontier;
import com.example.crawler.frontier.Politeness;
import com.example.crawler.frontier.UrlRecord;
import com.example.crawler.host.Hosts;
import com.example.crawler.url.Fingerprint;
import com.example.crawler.url.UrlFilter;
import com.example.crawler.url.UrlNormalizer;
import com.example.crawler.url.UrlSeen;
import java.net.URI;
import java.net.http.HttpClient;
import java.time.Clock;
import java.time.Duration;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.random.RandomGenerator;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * The politeness guarantee seen from the websites' side, in real time: 8 fetch slots crawl several hosts at once,
 * yet the synthetic web never sees two requests to one host at the same time, and between the end of one request
 * and the start of the next to the same host there is always at least the host's delay. Only the frontier, the
 * fetcher and the crawl loop are used here (no database), with the system clock.
 */
@Testcontainers
class PolitenessRealTimeIT {
    @Container
    static final GenericContainer<?> WEB = SyntheticWeb.container();

    static final Duration DELAY = Duration.ofMillis(300);
    static final Politeness.Settings FIXED = new Politeness.Settings(DELAY, DELAY, Duration.ofSeconds(10), Duration.ZERO,
        1000, 0, Duration.ofSeconds(5), 3, Duration.ofSeconds(1), Duration.ofSeconds(5));

    @Test
    void neverTwoRequestsAtOnceAndAlwaysTheGapPerHost() throws Exception {
        Clock clock = Clock.systemUTC();
        Hosts hosts = new Hosts(DELAY, clock);
        Frontier frontier = new Frontier(clock, hosts, new Politeness(FIXED, Fetcher.TOKEN, RandomGenerator.getDefault()));
        Fetcher fetcher = new Fetcher(Fetcher.httpClient(SyntheticWeb.proxy(WEB), HttpClient.Redirect.NEVER),
            Fetcher.httpClient(SyntheticWeb.proxy(WEB), HttpClient.Redirect.NORMAL), hosts,
            new FetchResults(clock, Fetcher.TIMEOUT), clock, Duration.ofHours(24), Duration.ofHours(1));
        UrlSeen seen = new UrlSeen();
        UrlFilter filter = new UrlFilter(2000, 12);
        Map<String, Integer> perHost = new ConcurrentHashMap<>();

        // A minimal pipeline: follow links, same seen-set, filter and a budget of 15 URLs per host.
        CrawlLoop loop = new CrawlLoop(frontier, fetcher, (url, r) -> {
            if (r.outcome() != FetchResult.Outcome.FETCHED || r.body() == null) return;
            for (String href : PageParser.html(r.body(), r.finalUri().toString()).links()) {
                UrlNormalizer.resolve(r.finalUri(), href).filter(n -> filter.check(n).isEmpty()).ifPresent(n -> add(n, frontier, seen, perHost));
            }
        }, () -> { }, 8, Duration.ofSeconds(1));
        for (String s : List.of("http://blog.example.org/", "http://docs.example.com/", "http://calendar.example.org/events",
                "http://mirror.example.org/")) {
            add(s, frontier, seen, perHost);
        }

        loop.start();
        int stable = 0;
        int last = -1;
        long deadline = System.nanoTime() + Duration.ofSeconds(60).toNanos();
        while (stable < 10 && System.nanoTime() < deadline) {      // poll until the crawl has been quiet for 2 s
            int now = new SyntheticWeb.Client(WEB).log().size();
            stable = (now == last && frontier.size() == 0) ? stable + 1 : 0;
            last = now;
            java.util.concurrent.locks.LockSupport.parkNanos(Duration.ofMillis(200).toNanos());
        }
        loop.stop();

        List<Hit> log = new SyntheticWeb.Client(WEB).log();
        assertThat(log).hasSizeGreaterThan(30);
        assertThat(log).allSatisfy(h -> assertThat(h.inFlightOnHost()).as(h.host() + h.target()).isEqualTo(1));
        Map<String, List<Hit>> byHost = log.stream().collect(Collectors.groupingBy(Hit::host));
        for (List<Hit> hits : byHost.values()) {
            List<Hit> sorted = hits.stream().sorted(Comparator.comparingLong(Hit::startMicros)).toList();
            for (int i = 1; i < sorted.size(); i++) {
                Hit prev = sorted.get(i - 1);
                Hit next = sorted.get(i);
                if (prev.status() / 100 == 3) continue;          // same-host redirects are followed at once, by design
                assertThat(next.startMicros() - prev.endMicros()).as(next.host() + next.target())
                    .isGreaterThanOrEqualTo(DELAY.toNanos() / 1000);
            }
        }
        // ... while different hosts were fetched in parallel
        assertThat(maxOverlap(log)).isGreaterThan(1);
    }

    static void add(String url, Frontier frontier, UrlSeen seen, Map<String, Integer> perHost) {
        String n = UrlNormalizer.normalize(url).orElseThrow();
        long fp = Fingerprint.of(n);
        String host = UrlRecord.hostOf(URI.create(n));
        if (perHost.getOrDefault(host, 0) >= 15 || !seen.add(fp)) return;
        perHost.merge(host, 1, Integer::sum);
        frontier.add(UrlRecord.of(fp, n, UrlRecord.Kind.PAGE, 0, 1.0));
    }

    static int maxOverlap(List<Hit> log) {
        int max = 0;
        for (Hit h : log) {
            int at = (int) log.stream().filter(o -> o.startMicros() <= h.startMicros() && o.endMicros() > h.startMicros()).count();
            max = Math.max(max, at);
        }
        return max;
    }
}
