package com.example.crawler.fetch;

import static java.util.concurrent.CompletableFuture.completedFuture;

import com.example.crawler.fetch.FetchResult.Outcome;
import com.example.crawler.frontier.UrlRecord;
import com.example.crawler.host.HostState;
import com.example.crawler.host.Hosts;
import com.example.crawler.robots.RobotsRules;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.net.ProxySelector;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;

/**
 * The fetch path of article 290: robots.txt first (fetched as its own turn of the host's politeness clock and
 * cached), then a GET with timeouts, our User-Agent and conditional headers. Same-host redirects are followed
 * at once (up to five); a redirect to another host is handed back so the target enters the frontier of its
 * own host, where that host's robots.txt and politeness apply.
 */
public class Fetcher {
    public static final String TOKEN = "ExampleCrawler";
    public static final String USER_AGENT = "Mozilla/5.0 (compatible; ExampleCrawler/1.0; +https://search.example.org/crawler)";
    public static final int MAX_BODY_BYTES = 5 * 1024 * 1024;
    public static final int MAX_REDIRECTS = 5;
    public static final Duration TIMEOUT = Duration.ofSeconds(30);
    /** Google's documented limit for using the last good robots.txt while the file is unreachable. */
    static final Duration ROBOTS_STALE_LIMIT = Duration.ofDays(30);

    private final HttpClient http;          // redirects not followed: we decide per redirect
    private final HttpClient robotsHttp;    // follows redirects (RFC 9309: at least five), even to another host
    private final Hosts hosts;
    private final FetchResults results;
    private final Clock clock;
    private final Duration robotsTtl;
    private final Duration robotsRetry;

    public Fetcher(HttpClient http, HttpClient robotsHttp, Hosts hosts, FetchResults results, Clock clock,
                   Duration robotsTtl, Duration robotsRetry) {
        this.http = http;
        this.robotsHttp = robotsHttp;
        this.hosts = hosts;
        this.results = results;
        this.clock = clock;
        this.robotsTtl = robotsTtl;
        this.robotsRetry = robotsRetry;
    }

    /** Connect timeout 10 s, HTTP/1.1 with keep-alive. {@code proxy} (host:port) routes every request through one
     *  server: the tests use it to send all fake hosts to the synthetic web. */
    public static HttpClient httpClient(String proxy, HttpClient.Redirect redirects) {
        HttpClient.Builder b = HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(Duration.ofSeconds(10))
            .followRedirects(redirects)
            .executor(Executors.newVirtualThreadPerTaskExecutor());
        if (proxy != null && !proxy.isBlank()) {
            String[] hp = proxy.split(":");
            b.proxy(ProxySelector.of(new InetSocketAddress(hp[0], Integer.parseInt(hp[1]))));
        }
        return b.build();
    }

    /** Called by the frontier for each due URL; everything here is per host and local. */
    public CompletableFuture<FetchResult> fetch(UrlRecord url) {
        HostState host = hosts.get(url.host());
        if (host.blocked())
            return completedFuture(FetchResult.blocked(url));
        if (host.robotsStale(clock.instant()))
            return fetchRobots(url, host);                      // robots.txt first, as its own polite request
        if (!host.robots().allows(TOKEN, url.pathAndQuery()))
            return completedFuture(FetchResult.disallowed(url));
        return get(url, url.uri(), 0);
    }

    private CompletableFuture<FetchResult> get(UrlRecord url, URI target, int redirects) {
        HttpRequest.Builder req = HttpRequest.newBuilder(target)
            .timeout(TIMEOUT)                                   // 30 s; connecting has its own 10 s limit
            .header("User-Agent", USER_AGENT)
            .header("Accept", url.kind() == UrlRecord.Kind.SITEMAP ? "application/xml, text/xml" : "text/html, application/xhtml+xml")
            .header("Accept-Encoding", "gzip");
        if (redirects == 0) url.conditionalHeaders().forEach(req::header);    // If-None-Match, If-Modified-Since
        long started = System.nanoTime();
        return http.sendAsync(req.build(), BodyHandlers.ofInputStream())
            .thenApply(resp -> results.from(url, resp, MAX_BODY_BYTES, started))     // 5 MB cap, after gunzip
            .thenCompose(r -> followSameHost(url, r, redirects))   // same host: up to 5; other hosts: the frontier
            .exceptionally(e -> FetchResult.networkError(url, e, started));
    }

    private CompletableFuture<FetchResult> followSameHost(UrlRecord url, FetchResult r, int redirects) {
        if (r.outcome() != Outcome.REDIRECTED || r.location() == null) return completedFuture(r);
        URI next = URI.create(r.location());
        if (!url.host().equals(UrlRecord.hostOf(next))) return completedFuture(r);     // other host: via the frontier
        if (redirects + 1 > MAX_REDIRECTS) return completedFuture(r.withOutcome(Outcome.TOO_MANY_REDIRECTS));
        String path = next.getRawPath() + (next.getRawQuery() == null ? "" : "?" + next.getRawQuery());
        if (!hosts.get(url.host()).robots().allows(TOKEN, path)) return completedFuture(r);
        return get(url, next, redirects + 1)
            .thenApply(after -> after.redirectedFrom(r.status()));    // remember how the original URL answered
    }

    /** GET /robots.txt and cache what it says: 2xx rules, 4xx no rules, 5xx or no answer = disallow everything. */
    private CompletableFuture<FetchResult> fetchRobots(UrlRecord url, HostState host) {
        URI robotsUri = url.uri().resolve("/robots.txt");
        HttpRequest req = HttpRequest.newBuilder(robotsUri)
            .timeout(TIMEOUT)
            .header("User-Agent", USER_AGENT)
            .build();
        long started = System.nanoTime();
        return robotsHttp.sendAsync(req, BodyHandlers.ofInputStream())
            .thenApply(resp -> {
                String body = resp.statusCode() / 100 == 2 ? readText(resp) : "";
                cacheRobots(host, resp.statusCode(), body);
                return FetchResult.robots(url, resp.statusCode(), Duration.ofNanos(System.nanoTime() - started));
            })
            .exceptionally(e -> {
                cacheRobots(host, 0, "");
                return FetchResult.robots(url, 0, Duration.ofNanos(System.nanoTime() - started));
            });
    }

    private void cacheRobots(HostState host, int status, String body) {
        Instant now = clock.instant();
        boolean unreachable = status == 0 || status == 429 || status >= 500;
        if (unreachable) {
            // RFC 9309: assume complete disallow, but a cached copy may be used while the file is unreachable.
            boolean goodCopy = host.robotsStatus() != null && host.robotsStatus() / 100 == 2
                && host.robotsFetchedAt() != null && host.robotsFetchedAt().plus(ROBOTS_STALE_LIMIT).isAfter(now);
            if (goodCopy) {
                host.robotsRetryAt(now.plus(robotsRetry));
            } else {
                host.robots(RobotsRules.disallowAll(), status, body, now, now.plus(robotsRetry));
            }
        } else {
            host.robots(RobotsRules.fromResponse(status, body), status, body, now, now.plus(robotsTtl));
        }
    }

    private static String readText(HttpResponse<InputStream> resp) {
        try (InputStream in = resp.body()) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            FetchResults.readCapped(in, out, RobotsRules.MAX_BYTES);
            return out.toString(StandardCharsets.UTF_8);
        } catch (IOException e) {
            return "";
        }
    }
}
