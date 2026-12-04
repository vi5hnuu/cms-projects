package com.example.crawler.frontier;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.crawler.fetch.FetchResult;
import com.example.crawler.fetch.FetchResult.Outcome;
import com.example.crawler.host.HostState;
import com.example.crawler.robots.RobotsRules;
import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.random.RandomGenerator;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Article 291's adaptive delay, rule by rule, with the settings of application.yml. */
class PolitenessTest {
    static final Politeness.Settings SETTINGS = new Politeness.Settings(Duration.ofSeconds(2), Duration.ofMillis(500),
        Duration.ofMinutes(10), Duration.ofMillis(250), 5, 10, Duration.ofSeconds(1), 3, Duration.ofMinutes(1), Duration.ofHours(1));
    static final UrlRecord URL = UrlRecord.of(1, "http://news.example.com/", UrlRecord.Kind.PAGE, 0, 1.0);

    Politeness politeness;
    HostState host;

    @BeforeEach
    void setUp() {
        politeness = new Politeness(SETTINGS, "ExampleCrawler", RandomGenerator.of("L64X128MixRandom"));
        host = new HostState("news.example.com", SETTINGS.initialDelay(), Instant.EPOCH);
    }

    static FetchResult answer(int status, long millis, Duration retryAfter) {
        Outcome o = status == 0 ? Outcome.NETWORK_ERROR : status == 429 || status == 503 ? Outcome.SLOW_DOWN
            : status >= 500 ? Outcome.SERVER_ERROR : Outcome.FETCHED;
        return new FetchResult(URL, o, status, URI.create("http://news.example.com/"), 0, "text/html", null, false, null, null,
            null, retryAfter, Duration.ofMillis(millis), null);
    }

    Politeness.Next feed(FetchResult r) {
        Politeness.Next next = politeness.next(host.delay(), host, r);
        host.delay(next.delay());
        return next;
    }

    @Test
    void healthyFastAnswersShortenTheDelayStepByStepDownToTheFloor() {
        for (int i = 0; i < 4; i++) feed(answer(200, 40, null));
        assertThat(host.delay()).isEqualTo(Duration.ofSeconds(2));           // not yet: 5 in a row needed
        feed(answer(200, 40, null));
        assertThat(host.delay()).isEqualTo(Duration.ofMillis(1750));
        for (int i = 0; i < 100; i++) feed(answer(200, 40, null));
        assertThat(host.delay()).isEqualTo(Duration.ofMillis(500));           // 2 s -> 0.5 s, as in article 291's figure
    }

    @Test
    void theDelayIsAtLeastTenTimesTheLastDownloadTime() {
        feed(answer(200, 300, null));
        assertThat(host.delay()).isEqualTo(Duration.ofSeconds(3));
    }

    @Test
    void aSlowAnswerDoublesTheDelayAndTheTenfoldRuleCanAskForMore() {
        host.delay(Duration.ofMillis(500));
        Politeness.Next next = feed(answer(200, 1200, null));
        assertThat(next.delay()).isEqualTo(Duration.ofSeconds(12));           // max(2 x 0.5 s, 10 x 1.2 s)
    }

    @Test
    void muchSlowerThanUsualDoubles() {
        for (int i = 0; i < 3; i++) feed(answer(200, 100, null));            // this host usually answers in 100 ms
        host.delay(Duration.ofSeconds(20));
        assertThat(feed(answer(200, 1200, null)).delay()).isEqualTo(Duration.ofSeconds(40));
    }

    @Test
    void aHostThatIsAlwaysSlowSettlesAtTenTimesItsResponseTimeInsteadOfDoublingForever() {
        for (int i = 0; i < 4; i++) feed(answer(200, 1200, null));
        assertThat(host.delay()).isEqualTo(Duration.ofSeconds(12));
    }

    @Test
    void retryAfterOn503IsHonoredExactlyAndTheDelayDoubles() {
        Politeness.Next next = feed(answer(503, 30, Duration.ofSeconds(120)));
        assertThat(next.untilNext()).isEqualTo(Duration.ofSeconds(120));
        assertThat(next.delay()).isEqualTo(Duration.ofSeconds(4));            // resumes at 4 s, as in the figure
        Politeness.Next noHeader = feed(answer(429, 30, null));
        assertThat(noHeader.delay()).isEqualTo(Duration.ofSeconds(8));
        assertThat(noHeader.untilNext()).isEqualTo(Duration.ofSeconds(8));
    }

    @Test
    void anErrorStreakPausesTheHostWithExponentialBackoffAndJitter() {
        assertThat(feed(answer(500, 30, null)).untilNext()).isEqualTo(Duration.ofSeconds(4));
        assertThat(feed(answer(0, 30, null)).untilNext()).isEqualTo(Duration.ofSeconds(8));
        Duration third = feed(answer(500, 30, null)).untilNext();             // streak 3: pause 1 min, half of it random
        assertThat(third).isBetween(Duration.ofSeconds(30), Duration.ofSeconds(60));
        Duration fourth = feed(answer(500, 30, null)).untilNext();            // streak 4: 2 min
        assertThat(fourth).isBetween(Duration.ofSeconds(60), Duration.ofSeconds(120));
        assertThat(host.errorStreak()).isEqualTo(4);
        feed(answer(200, 30, null));
        assertThat(host.errorStreak()).isZero();
    }

    @Test
    void doublingStopsAtTheMaximum() {
        for (int i = 0; i < 20; i++) feed(answer(503, 30, null));
        assertThat(host.delay()).isEqualTo(Duration.ofMinutes(10));
    }

    @Test
    void crawlDelayAndTheOperatorsCapAreCeilingsOnTheRate() {
        host.robots(RobotsRules.parse("User-agent: *\nCrawl-delay: 3\n"), 200, "", Instant.EPOCH, Instant.MAX);
        for (int i = 0; i < 50; i++) feed(answer(200, 20, null));
        assertThat(host.delay()).isEqualTo(Duration.ofSeconds(3));
        host.maxRatePerS(0.2);
        feed(answer(200, 20, null));
        assertThat(host.delay()).isEqualTo(Duration.ofSeconds(5));
    }

    @Test
    void noRequestNoWait() {
        Politeness.Next next = politeness.next(host.delay(), host, FetchResult.disallowed(URL));
        assertThat(next.delay()).isEqualTo(Duration.ofSeconds(2));
        assertThat(next.untilNext()).isZero();
    }
}
