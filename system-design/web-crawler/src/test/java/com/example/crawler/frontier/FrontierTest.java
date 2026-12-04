package com.example.crawler.frontier;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.crawler.TestClock;
import com.example.crawler.fetch.FetchResult;
import com.example.crawler.fetch.FetchResult.Outcome;
import com.example.crawler.host.Hosts;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.random.RandomGenerator;
import org.junit.jupiter.api.Test;

/** The frontier of article 291 with a test clock: per-host queues behind a heap of host clocks. */
class FrontierTest {
    /** A fixed 2 s gap, as in article 291's comparison (no adaptation, no tenfold rule). */
    static final Politeness.Settings FIXED_2S = new Politeness.Settings(Duration.ofSeconds(2), Duration.ofSeconds(2),
        Duration.ofSeconds(2), Duration.ZERO, 1000, 0, Duration.ofHours(1), 100, Duration.ofMinutes(1), Duration.ofHours(1));

    final TestClock clock = new TestClock();
    final Hosts hosts = new Hosts(FIXED_2S.initialDelay(), clock);
    final Frontier frontier = new Frontier(clock, hosts, new Politeness(FIXED_2S, "ExampleCrawler", RandomGenerator.of("L64X128MixRandom")));
    long fp;

    UrlRecord url(String host, String path, double priority) {
        return UrlRecord.of(++fp, "http://" + host + path, UrlRecord.Kind.PAGE, 1, priority);
    }

    static FetchResult ok(UrlRecord u, Duration elapsed) {
        return new FetchResult(u, Outcome.FETCHED, 200, u.uri(), 0, "text/html", null, false, null, null, null, null, elapsed, null);
    }

    record Fetch(String host, double start) {}

    /**
     * Article 291's program, on the real frontier: 4 fetch slots, 0.5 s per fetch, a 2 s gap per host, 40 pages of a
     * big site discovered first, then 2 pages each of 30 small sites. A discrete-event run on the test clock.
     */
    @Test
    void perHostQueuesServeSmallSitesWithoutWaitingBehindTheBigOne() {
        for (int i = 0; i < 40; i++) frontier.add(url("big.example.com", "/p" + i, 0.5));
        for (int i = 0; i < 2; i++) for (int n = 0; n < 30; n++) frontier.add(url(String.format("site%02d.example.org", n), "/p" + i, 0.5));

        record Running(Instant end, UrlRecord url) {}
        PriorityQueue<Running> running = new PriorityQueue<>(Comparator.comparing(Running::end));
        List<Fetch> log = new ArrayList<>();
        Map<String, Integer> inFlight = new HashMap<>();
        while (true) {
            UrlRecord u;
            while (running.size() < 4 && (u = frontier.pollReady()) != null) {
                assertThat(inFlight.merge(u.host(), 1, Integer::sum)).isEqualTo(1);    // never two at once per host
                log.add(new Fetch(u.host(), seconds(clock.instant())));
                running.add(new Running(clock.instant().plusMillis(500), u));
            }
            Instant nextEnd = running.isEmpty() ? null : running.peek().end();
            Instant nextWake = running.size() < 4 ? frontier.nextWakeAt().orElse(null) : null;   // a ready host waits for a slot
            if (nextEnd == null && nextWake == null) break;
            Instant t = nextEnd == null ? nextWake : nextWake == null || nextEnd.isBefore(nextWake) ? nextEnd : nextWake;
            if (t.isAfter(clock.instant())) clock.set(t);
            while (!running.isEmpty() && !running.peek().end().isAfter(clock.instant())) {
                Running done = running.poll();
                inFlight.merge(done.url().host(), -1, Integer::sum);
                frontier.done(done.url(), ok(done.url(), Duration.ofMillis(500)));
            }
        }

        double end = log.stream().mapToDouble(f -> f.start() + 0.5).max().orElseThrow();
        double smallDone = log.stream().filter(f -> !f.host().equals("big.example.com")).mapToDouble(f -> f.start() + 0.5).max().orElseThrow();
        List<Double> big = log.stream().filter(f -> f.host().equals("big.example.com")).map(Fetch::start).sorted().toList();
        long burst = big.stream().mapToLong(b -> big.stream().filter(t -> t >= b && t < b + 10).count()).max().orElseThrow();
        assertThat(log).hasSize(100);
        assertThat(end).isEqualTo(100.0);          // the article: all done 100.0 s
        assertThat(smallDone).isEqualTo(8.0);      // small sites done 8.0 s
        assertThat(burst).isEqualTo(4);            // big site: max 4 requests in 10 s
    }

    @Test
    void theBestUrlOfAHostGoesFirst() {
        frontier.add(url("news.example.com", "/archive/2019/05", 0.2));
        frontier.add(url("news.example.com", "/", 0.9));
        frontier.add(url("news.example.com", "/world/storm-update", 0.8));
        List<String> order = new ArrayList<>();
        UrlRecord u;
        while (true) {
            u = frontier.pollReady();
            if (u == null) {
                if (frontier.nextWakeAt().isEmpty()) break;
                clock.set(frontier.nextWakeAt().get());
                continue;
            }
            order.add(u.uri().getPath());
            frontier.done(u, ok(u, Duration.ofMillis(50)));
        }
        assertThat(order).containsExactly("/", "/world/storm-update", "/archive/2019/05");
    }

    @Test
    void aHostIsNotAskedAgainBeforeItsClockEvenAfterItsQueueRanEmpty() {
        UrlRecord first = url("blog.example.org", "/a", 0.5);
        frontier.add(first);
        UrlRecord taken = frontier.pollReady();
        assertThat(frontier.pollReady()).isNull();
        frontier.done(taken, ok(taken, Duration.ofMillis(50)));           // queue now empty; clock = now + 2 s
        frontier.add(url("blog.example.org", "/b", 0.5));                  // a new URL arrives at once
        assertThat(frontier.pollReady()).isNull();                         // the clock still applies
        clock.advance(Duration.ofMillis(1999));
        assertThat(frontier.pollReady()).isNull();
        clock.advance(Duration.ofMillis(1));
        assertThat(frontier.pollReady().uri().getPath()).isEqualTo("/b");
    }

    @Test
    void whileARequestIsInFlightTheHostIsOutOfTheHeap() {
        frontier.add(url("docs.example.com", "/1", 0.5));
        frontier.add(url("docs.example.com", "/2", 0.5));
        UrlRecord one = frontier.pollReady();
        clock.advance(Duration.ofHours(1));                                // however late: one request at a time
        assertThat(frontier.pollReady()).isNull();
        assertThat(frontier.inFlight("docs.example.com")).isTrue();
        frontier.done(one, ok(one, Duration.ofMillis(50)));
        clock.advance(Duration.ofSeconds(2));
        assertThat(frontier.pollReady().uri().getPath()).isEqualTo("/2");
    }

    @Test
    void retryAfterPushesTheHostsClockAndTheUrlIsRetried() {
        UrlRecord u = url("slow.example.net", "/busy", 0.5);
        frontier.add(u);
        UrlRecord taken = frontier.pollReady();
        frontier.done(taken, new FetchResult(taken, Outcome.SLOW_DOWN, 503, taken.uri(), 0, null, null, false, null, null,
            null, Duration.ofSeconds(120), Duration.ofMillis(20), null));
        clock.advance(Duration.ofSeconds(119));
        assertThat(frontier.pollReady()).isNull();
        clock.advance(Duration.ofSeconds(1));
        UrlRecord again = frontier.pollReady();
        assertThat(again.uri().getPath()).isEqualTo("/busy");
        assertThat(again.attempts()).isEqualTo(1);
    }

    @Test
    void theRefetchHintRaisesAUrlAlreadyInMemory() {
        frontier.add(url("news.example.com", "/", 0.9));
        UrlRecord archive = url("news.example.com", "/archive/2019/05", 0.2);
        frontier.add(archive);
        assertThat(frontier.raise("news.example.com", archive.fp(), 2.0)).isTrue();
        assertThat(frontier.pollReady().uri().getPath()).isEqualTo("/archive/2019/05");
    }

    static double seconds(Instant t) {
        return Duration.between(TestClock.START, t).toMillis() / 1000.0;
    }
}
