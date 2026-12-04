package com.example.shortener.redirect;

import com.example.shortener.AppProperties;
import com.example.shortener.codes.Base62;
import com.example.shortener.codes.CodePermutation;
import com.example.shortener.codes.HighWaterMark;
import com.example.shortener.links.LinkRepository;
import com.example.shortener.links.LinkStatus;
import com.example.shortener.redirect.LinkCache.CachedLink;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Instant;
import java.util.Optional;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

/**
 * The read path of article 287, in order: could the code exist at all? -> in-process cache
 * (15 s, single-flight) -> Redis -> database. A single PostgreSQL stands in for "replica, then primary".
 * Each step counts in the metric links.lookup{source=...}, which the load test reads.
 */
@Component
public class LinkLookup {
    private static final Pattern SYNTAX = Pattern.compile("[0-9A-Za-z_-]{4,30}");

    private final Cache<String, CachedLink> local;
    private final LinkCache redis;
    private final LinkRepository repo;
    private final CodePermutation codes;
    private final HighWaterMark highWater;
    private final Clock clock;
    private final MeterRegistry meters;

    public LinkLookup(LinkCache redis, LinkRepository repo, CodePermutation codes, HighWaterMark highWater,
                      Clock clock, AppProperties props, MeterRegistry meters) {
        this.redis = redis;
        this.repo = repo;
        this.codes = codes;
        this.highWater = highWater;
        this.clock = clock;
        this.meters = meters;
        // Entries are never invalidated one by one; they expire, which is why the lifetime is short.
        this.local = Caffeine.newBuilder()
                .expireAfterWrite(props.localCacheTtl())
                .maximumSize(200_000)
                .ticker(() -> clock.millis() * 1_000_000L)
                .build();
    }

    public Lookup lookup(String code) {
        if (!couldExist(code)) return counted("filter", Lookup.UNKNOWN);

        // Single-flight: when the entry is missing or expired, one request loads it and the
        // others asking for the same code wait for that result instead of all going to Redis.
        String[] source = {"local"};
        CachedLink link = local.get(code, k -> load(k, source));
        if (link == null) return counted("miss", Lookup.UNKNOWN);   // not cached: it may be created any second
        return counted(source[0], answer(link));
    }

    private CachedLink load(String code, String[] source) {
        Optional<CachedLink> fromRedis = redis.get(code);
        if (fromRedis.isPresent()) {
            source[0] = "redis";
            return fromRedis.get();
        }
        Optional<CachedLink> fromDb = repo.findOptional(code).map(CachedLink::of);
        if (fromDb.isEmpty()) return null;
        redis.put(code, fromDb.get());
        source[0] = "db";
        return fromDb.get();
    }

    /**
     * Bad characters can't exist. An 8-letter-and-digit code is always generated (aliases may not
     * have that shape), so it decodes to an ID; an ID nobody has claimed yet was never issued.
     */
    private boolean couldExist(String code) {
        if (!SYNTAX.matcher(code).matches()) return false;
        if (!Base62.isGeneratedShape(code)) return true;   // an alias: only a lookup can tell
        return highWater.mayHaveIssued(codes.unpermute(Base62.decode(code)));
    }

    private Lookup answer(CachedLink l) {
        Instant now = clock.instant();
        if (l.status() == LinkStatus.BLOCKED) return new Lookup(Lookup.State.BLOCKED, null);
        boolean live = l.status() == LinkStatus.ACTIVE && (l.expiresAt() == null || l.expiresAt().isAfter(now));
        return live ? new Lookup(Lookup.State.ACTIVE, l.longUrl()) : new Lookup(Lookup.State.GONE, null);
    }

    private Lookup counted(String source, Lookup r) {
        meters.counter("links.lookup", "source", source).increment();
        return r;
    }
}
