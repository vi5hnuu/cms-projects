package com.example.crawler.fetch;

import com.example.crawler.frontier.UrlRecord;
import java.net.URI;
import java.time.Duration;

/**
 * What one turn of a fetch slot produced. The outcome drives two things: what the pipeline stores and
 * schedules (article 290's status table), and how the host's politeness delay adapts (article 291).
 */
public record FetchResult(UrlRecord url, Outcome outcome, int status, URI finalUri, int redirectStatus,
                          String contentType, byte[] body, boolean truncated, String etag, String lastModified,
                          String location, Duration retryAfter, Duration elapsed, String error) {

    public static final int MAX_ATTEMPTS = 3;

    public enum Outcome {
        FETCHED,            // 2xx
        NOT_MODIFIED,       // 304 to a conditional GET
        REDIRECTED,         // 3xx to another host: the target goes through the frontier of its own host
        TOO_MANY_REDIRECTS, // more than five same-host redirects
        GONE,               // 404, 410
        CLIENT_ERROR,       // other 4xx
        SLOW_DOWN,          // 429, 503: slow the whole host, honor Retry-After
        SERVER_ERROR,       // other 5xx
        NETWORK_ERROR,      // timeout, refused, reset, DNS
        ROBOTS,             // this turn fetched robots.txt; the URL goes back to the head of its queue
        DISALLOWED,         // robots.txt says no: nothing was sent
        BLOCKED             // the operator blocked the host: nothing was sent
    }

    public enum Health { OK, SLOW_DOWN, ERROR, NO_REQUEST }

    public static FetchResult disallowed(UrlRecord url) {
        return of(url, Outcome.DISALLOWED, 0, Duration.ZERO);
    }

    public static FetchResult blocked(UrlRecord url) {
        return of(url, Outcome.BLOCKED, 0, Duration.ZERO);
    }

    public static FetchResult robots(UrlRecord url, int status, Duration elapsed) {
        return of(url, Outcome.ROBOTS, status, elapsed);
    }

    public static FetchResult networkError(UrlRecord url, Throwable e, long startedNanos) {
        Throwable cause = e.getCause() != null && e.getCause() != e ? e.getCause() : e;
        return new FetchResult(url, Outcome.NETWORK_ERROR, 0, url.uri(), 0, null, null, false, null, null, null, null,
            Duration.ofNanos(System.nanoTime() - startedNanos), cause.getClass().getSimpleName() + ": " + cause.getMessage());
    }

    static FetchResult of(UrlRecord url, Outcome outcome, int status, Duration elapsed) {
        return new FetchResult(url, outcome, status, url.uri(), 0, null, null, false, null, null, null, null, elapsed, null);
    }

    /** Did a request reach the host? Only then does the turn count against its politeness. */
    public Health health() {
        return switch (outcome) {
            case DISALLOWED, BLOCKED -> Health.NO_REQUEST;
            case SLOW_DOWN -> Health.SLOW_DOWN;
            case SERVER_ERROR, NETWORK_ERROR -> Health.ERROR;
            case ROBOTS -> status == 0 || (status >= 500 && status != 503) ? Health.ERROR
                : status == 429 || status == 503 ? Health.SLOW_DOWN : Health.OK;
            default -> Health.OK;
        };
    }

    /** Should the URL go back into its host's queue (rather than be finished for now)? */
    public boolean requeue() {
        return switch (outcome) {
            case ROBOTS -> true;                                           // the page itself hasn't been tried yet
            case SLOW_DOWN, SERVER_ERROR, NETWORK_ERROR -> url.attempts() + 1 < MAX_ATTEMPTS;
            default -> false;
        };
    }

    public FetchResult redirectedFrom(int firstStatus) {
        return new FetchResult(url, outcome, status, finalUri, firstStatus, contentType, body, truncated, etag,
            lastModified, location, retryAfter, elapsed, error);
    }

    public FetchResult withOutcome(Outcome o) {
        return new FetchResult(url, o, status, finalUri, redirectStatus, contentType, body, truncated, etag,
            lastModified, location, retryAfter, elapsed, error);
    }
}
