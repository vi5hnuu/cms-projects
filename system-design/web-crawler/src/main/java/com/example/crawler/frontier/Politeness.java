package com.example.crawler.frontier;

import com.example.crawler.fetch.FetchResult;
import com.example.crawler.host.HostState;
import java.time.Duration;
import java.util.random.RandomGenerator;

/**
 * Article 291's adaptive delay, one host at a time: shorten it a little after a run of fast, healthy answers;
 * double it on a slow answer, a timeout or a 5xx; on 429/503 double it and wait exactly what Retry-After asks;
 * after an error streak pause the host with exponential backoff and jitter. Never less than a multiple of the
 * last download time, never faster than Crawl-delay or the operator's rate cap.
 */
public class Politeness {

    public record Settings(
            Duration initialDelay,       // for a host we know nothing about (article 289: 2 s)
            Duration minDelay,           // the floor the speed-up stops at
            Duration maxDelay,           // the delay never doubles past this
            Duration speedUpStep,        // additive speed-up after a healthy run
            int healthyRun,              // fast, successful answers in a row needed for one step
            int responseTimeFactor,      // delay >= factor x last download time (0 turns the rule off)
            Duration slowResponse,       // an answer at least this slow, and much slower than usual, doubles the delay
            int pauseAfterErrors,        // error streak that pauses the host
            Duration pauseBase,          // first pause; doubles with every further error
            Duration pauseMax) {}

    /** The host's new delay, and how long until its next request (longer than the delay after Retry-After or a pause). */
    public record Next(Duration delay, Duration untilNext) {}

    private final Settings s;
    private final String token;
    private final RandomGenerator random;

    public Politeness(Settings settings, String token, RandomGenerator random) {
        this.s = settings;
        this.token = token;
        this.random = random;
    }

    public Next next(Duration current, HostState host, FetchResult r) {
        if (r.health() == FetchResult.Health.NO_REQUEST) return new Next(current, Duration.ZERO);  // nothing was sent
        Duration delay = current;
        Duration wait = Duration.ZERO;
        switch (r.health()) {
            case SLOW_DOWN -> {                                  // 429 / 503: the site asked us to slow down
                host.healthyRun(0);
                delay = current.multipliedBy(2);
                if (r.retryAfter() != null) wait = r.retryAfter();
            }
            case ERROR -> {                                      // 5xx, timeout, connection failure
                host.healthyRun(0);
                host.errorStreak(host.errorStreak() + 1);
                delay = current.multipliedBy(2);
                if (host.errorStreak() >= s.pauseAfterErrors()) wait = pause(host.errorStreak());
            }
            default -> {
                host.errorStreak(0);
                if (r.outcome() != FetchResult.Outcome.ROBOTS && slow(host, r.elapsed())) {   // robots.txt says nothing about page speed
                    host.healthyRun(0);
                    delay = current.multipliedBy(2);             // multiplicative slow-down
                } else {
                    host.healthyRun(host.healthyRun() + 1);
                    if (host.healthyRun() >= s.healthyRun()) {
                        host.healthyRun(0);
                        delay = current.minus(s.speedUpStep());  // additive speed-up
                    }
                }
            }
        }
        delay = max(delay, s.minDelay());
        delay = max(delay, r.elapsed().multipliedBy(s.responseTimeFactor()));
        delay = min(delay, s.maxDelay());
        delay = max(delay, ceilingDelay(host));                  // Crawl-delay and the operator's cap always win
        return new Next(delay, max(wait, delay));
    }

    /** Slow = at least {@code slowResponse}, and more than twice what this host usually takes (if we know that yet). */
    private boolean slow(HostState host, Duration elapsed) {
        Duration usual = host.usualResponse();
        host.observeResponse(elapsed);
        return elapsed.compareTo(s.slowResponse()) >= 0 && (usual == null || elapsed.compareTo(usual.multipliedBy(2)) > 0);
    }

    /** The smallest delay the host's own rules allow: Crawl-delay (a ceiling on our rate) and the control API's cap. */
    public Duration ceilingDelay(HostState host) {
        Duration d = host.robots().crawlDelay(token).orElse(Duration.ZERO);
        Double rate = host.maxRatePerS();
        if (rate != null && rate > 0) d = max(d, Duration.ofMillis(Math.round(1000 / rate)));
        return d;
    }

    /** Exponential backoff with "equal jitter": half the backoff fixed, half random. */
    Duration pause(int streak) {
        long base = s.pauseBase().toMillis() << Math.min(streak - s.pauseAfterErrors(), 20);
        long capped = Math.min(base, s.pauseMax().toMillis());
        return Duration.ofMillis(capped / 2 + random.nextLong(capped / 2 + 1));
    }

    private static Duration max(Duration a, Duration b) {
        return a.compareTo(b) >= 0 ? a : b;
    }

    private static Duration min(Duration a, Duration b) {
        return a.compareTo(b) <= 0 ? a : b;
    }
}
