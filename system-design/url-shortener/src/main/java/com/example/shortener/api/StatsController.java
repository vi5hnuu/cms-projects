package com.example.shortener.api;

import com.example.shortener.AppProperties.Account;
import com.example.shortener.clicks.StatsRepository;
import com.example.shortener.clicks.StatsRepository.Bucket;
import com.example.shortener.links.ApiException;
import com.example.shortener.links.LinkService;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Set;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * GET /v1/links/{code}/clicks: aggregated counts only, never raw events (article 286).
 * complete_until says up to when the counts are final, so a dashboard can show the last
 * minutes as still arriving rather than as a drop.
 */
@RestController
public class StatsController {
    private static final Set<String> INTERVALS = Set.of("minute", "hour", "day");

    private final LinkService links;
    private final StatsRepository stats;
    private final Clock clock;

    public StatsController(LinkService links, StatsRepository stats, Clock clock) {
        this.links = links;
        this.stats = stats;
        this.clock = clock;
    }

    record BucketView(Instant start, String country, long clicks, long botFetches) {}
    record ClicksResponse(String code, String interval, Instant from, Instant to, Instant completeUntil, List<BucketView> buckets) {}

    @GetMapping("/v1/links/{code}/clicks")
    ClicksResponse clicks(@RequestAttribute(ApiKeyFilter.ACCOUNT) Account account, @PathVariable String code,
                          @RequestParam(required = false) String from, @RequestParam(required = false) String to,
                          @RequestParam(defaultValue = "day") String interval, @RequestParam(required = false) String by) {
        links.get(account.ownerId(), code);   // 404 unless it's the caller's link
        if (!INTERVALS.contains(interval)) throw ApiException.badRequest("interval must be minute, hour or day");
        if (by != null && !by.equals("country")) throw ApiException.badRequest("by must be country");
        Instant now = clock.instant();
        Instant start = from == null ? now.minus(7, ChronoUnit.DAYS).truncatedTo(ChronoUnit.DAYS) : parse(from, false);
        Instant end = to == null ? now.plus(1, ChronoUnit.MINUTES) : parse(to, true);
        List<BucketView> buckets = stats.buckets(code, start, end, interval, by != null).stream()
                .map((Bucket b) -> new BucketView(b.start(), b.country(), b.clicks(), b.botFetches())).toList();
        return new ClicksResponse(code, interval, start, end, stats.completeUntil(), buckets);
    }

    /** A date (whole day; "to" is inclusive) or an instant. */
    private static Instant parse(String s, boolean endOfDay) {
        try {
            if (s.length() == 10) {
                LocalDate d = LocalDate.parse(s);
                return (endOfDay ? d.plusDays(1) : d).atStartOfDay(ZoneOffset.UTC).toInstant();
            }
            return Instant.parse(s);
        } catch (DateTimeParseException e) {
            throw ApiException.badRequest("from/to must be a date (2026-11-26) or an instant (2026-11-26T09:00:00Z)");
        }
    }
}
