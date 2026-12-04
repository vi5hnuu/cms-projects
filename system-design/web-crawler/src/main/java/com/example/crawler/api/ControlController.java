package com.example.crawler.api;

import com.example.crawler.crawl.CrawlPipeline;
import com.example.crawler.crawl.HostRepository;
import com.example.crawler.crawl.PagesFetched;
import com.example.crawler.crawl.UrlRepository;
import com.example.crawler.frontier.Frontier;
import com.example.crawler.frontier.Politeness;
import com.example.crawler.frontier.UrlRecord;
import com.example.crawler.host.HostState;
import com.example.crawler.host.Hosts;
import com.example.crawler.url.Fingerprint;
import com.example.crawler.url.UrlNormalizer;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Article 289's control API, plus read access to the pages.fetched log and to one URL's record. */
@RestController
public class ControlController {
    /** A refetch request is a hint that raises priority; robots.txt and politeness still decide when. */
    static final double REFETCH_PRIORITY = 2.0;

    public record UrlList(List<String> urls) {}

    public record Result(String url, String result) {}

    public record Policy(Double maxRatePerS, Boolean blocked) {}

    public record Robots(Integer status, Instant fetchedAt, Instant expiresAt, String body) {}

    public record HostView(String host, long delayMs, Instant nextFetchAt, Robots robots, int errorStreak, boolean blocked,
                           Double maxRatePerS, int urlCount, int queued, boolean inFlight) {}

    public record UrlView(String url, String fingerprint, String state, Integer lastStatus, Instant lastFetchedAt,
                          Instant nextFetchAt, long revisitSeconds, double priority, int fetches, int changes, boolean inFrontier) {}

    private final CrawlPipeline pipeline;
    private final Hosts hosts;
    private final HostRepository hostRepo;
    private final UrlRepository urls;
    private final PagesFetched events;
    private final Frontier frontier;
    private final Politeness politeness;
    private final Clock clock;

    public ControlController(CrawlPipeline pipeline, Hosts hosts, HostRepository hostRepo, UrlRepository urls,
                             PagesFetched events, Frontier frontier, Politeness politeness, Clock clock) {
        this.pipeline = pipeline;
        this.hosts = hosts;
        this.hostRepo = hostRepo;
        this.urls = urls;
        this.events = events;
        this.frontier = frontier;
        this.politeness = politeness;
        this.clock = clock;
    }

    @PostMapping("/v1/seeds")
    public ResponseEntity<List<Result>> seeds(@RequestBody UrlList body) {
        Set<HostState> touched = new LinkedHashSet<>();
        List<Result> out = new ArrayList<>();
        for (String url : body.urls()) {
            CrawlPipeline.Admission a = pipeline.admit(url, UrlRecord.Kind.PAGE, 0, 1.0, clock.instant(), touched);
            out.add(new Result(url, a.name().toLowerCase(Locale.ROOT)));
        }
        touched.forEach(hostRepo::save);
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(out);
    }

    @PostMapping("/v1/refetch")
    public ResponseEntity<List<Result>> refetch(@RequestBody UrlList body) {
        List<Result> out = new ArrayList<>();
        for (String url : body.urls()) {
            Optional<UrlRepository.UrlRow> row = UrlNormalizer.normalize(url).map(Fingerprint::of).flatMap(urls::find);
            if (row.isEmpty()) {
                out.add(new Result(url, "unknown"));
                continue;
            }
            urls.hint(row.get().fp(), REFETCH_PRIORITY, clock.instant());
            if (row.get().inFrontier()) frontier.raise(row.get().host(), row.get().fp(), REFETCH_PRIORITY);
            out.add(new Result(url, "queued"));
        }
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(out);
    }

    @PutMapping("/v1/hosts/{host}/policy")
    public HostView policy(@PathVariable String host, @RequestBody Policy policy) {
        HostState h = hosts.get(host.toLowerCase(Locale.ROOT));
        if (policy.blocked() != null) h.blocked(policy.blocked());
        if (policy.maxRatePerS() != null) {
            h.maxRatePerS(policy.maxRatePerS() > 0 ? policy.maxRatePerS() : null);
            Duration floor = politeness.ceilingDelay(h);
            if (h.delay().compareTo(floor) < 0) h.delay(floor);     // applies from the next request on
        }
        hostRepo.save(h);
        return view(h);
    }

    @GetMapping("/v1/hosts/{host}")
    public ResponseEntity<HostView> host(@PathVariable String host) {
        HostState h = hosts.find(host.toLowerCase(Locale.ROOT));
        return h == null ? ResponseEntity.notFound().build() : ResponseEntity.ok(view(h));
    }

    @GetMapping("/v1/urls")
    public ResponseEntity<UrlView> url(@RequestParam String url) {
        return UrlNormalizer.normalize(url).map(Fingerprint::of).flatMap(urls::find)
            .map(r -> ResponseEntity.ok(new UrlView(r.url(), Fingerprint.hex(r.fp()), r.state(), r.lastStatus(),
                r.lastFetchedAt(), r.nextFetchAt(), r.revisit().toSeconds(), r.priority(), r.fetches(), r.changes(), r.inFrontier())))
            .orElse(ResponseEntity.notFound().build());
    }

    @GetMapping("/v1/events")
    public List<PagesFetched.Event> events(@RequestParam(defaultValue = "0") long after,
                                           @RequestParam(defaultValue = "100") int limit) {
        return events.after(after, Math.min(limit, 1000));
    }

    private HostView view(HostState h) {
        return new HostView(h.host(), h.delay().toMillis(), h.nextFetchAt(),
            new Robots(h.robotsStatus(), h.robotsFetchedAt(), h.robotsExpiresAt(), h.robotsBody()),
            h.errorStreak(), h.blocked(), h.maxRatePerS(), h.urlCount(), frontier.queued(h.host()), frontier.inFlight(h.host()));
    }
}
