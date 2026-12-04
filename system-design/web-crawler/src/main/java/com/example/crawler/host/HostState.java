package com.example.crawler.host;

import com.example.crawler.robots.RobotsRules;
import java.time.Duration;
import java.time.Instant;

/**
 * Article 289's host record: the cached robots.txt, the current delay between requests, the politeness clock
 * (earliest start of the next request), the error streak, the operator's policy and the URL budget used.
 * Shared by the fetcher, the frontier and the control API, hence synchronized.
 */
public class HostState {
    private final String host;
    private Duration delay;
    private Instant nextFetchAt;
    private RobotsRules robots = RobotsRules.allowAll();
    private Integer robotsStatus;          // null: never fetched; 0: network error or timeout
    private String robotsBody;
    private Instant robotsFetchedAt;
    private Instant robotsExpiresAt;       // null or past: fetch robots.txt before the next page
    private int errorStreak;
    private int healthyRun;
    private Duration usualResponse;        // moving average of download times (memory only)
    private boolean blocked;
    private Double maxRatePerS;
    private int urlCount;

    public HostState(String host, Duration delay, Instant nextFetchAt) {
        this.host = host;
        this.delay = delay;
        this.nextFetchAt = nextFetchAt;
    }

    public String host() { return host; }

    public synchronized Duration delay() { return delay; }
    public synchronized void delay(Duration d) { delay = d; }
    public synchronized Instant nextFetchAt() { return nextFetchAt; }
    public synchronized void nextFetchAt(Instant t) { nextFetchAt = t; }

    public synchronized RobotsRules robots() { return robots; }
    public synchronized Integer robotsStatus() { return robotsStatus; }
    public synchronized String robotsBody() { return robotsBody; }
    public synchronized Instant robotsFetchedAt() { return robotsFetchedAt; }
    public synchronized Instant robotsExpiresAt() { return robotsExpiresAt; }

    public synchronized boolean robotsStale(Instant now) {
        return robotsExpiresAt == null || !now.isBefore(robotsExpiresAt);
    }

    public synchronized void robots(RobotsRules rules, Integer status, String body, Instant fetchedAt, Instant expiresAt) {
        this.robots = rules;
        this.robotsStatus = status;
        this.robotsBody = body;
        this.robotsFetchedAt = fetchedAt;
        this.robotsExpiresAt = expiresAt;
    }

    /** Keep the rules we have (an unreachable robots.txt may be answered from cache), retry at {@code expiresAt}. */
    public synchronized void robotsRetryAt(Instant expiresAt) {
        this.robotsExpiresAt = expiresAt;
    }

    public synchronized int errorStreak() { return errorStreak; }
    public synchronized void errorStreak(int n) { errorStreak = n; }
    public synchronized int healthyRun() { return healthyRun; }
    public synchronized void healthyRun(int n) { healthyRun = n; }

    public synchronized Duration usualResponse() { return usualResponse; }

    /** Folds one download time into the host's usual response time (exponential moving average). */
    public synchronized void observeResponse(Duration d) {
        usualResponse = usualResponse == null ? d : usualResponse.multipliedBy(7).plus(d.multipliedBy(3)).dividedBy(10);
    }

    public synchronized boolean blocked() { return blocked; }
    public synchronized void blocked(boolean b) { blocked = b; }
    public synchronized Double maxRatePerS() { return maxRatePerS; }
    public synchronized void maxRatePerS(Double r) { maxRatePerS = r; }

    public synchronized int urlCount() { return urlCount; }
    public synchronized void urlCount(int n) { urlCount = n; }

    /** Takes one URL from the host's budget; false if the budget is used up. */
    public synchronized boolean spendBudget(int budget) {
        if (urlCount >= budget) return false;
        urlCount++;
        return true;
    }
}
