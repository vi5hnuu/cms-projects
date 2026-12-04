package com.example.shortener.redirect;

import com.example.shortener.AppProperties;
import com.example.shortener.links.Link;
import com.example.shortener.links.LinkStatus;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.stereotype.Component;

/**
 * The regional Redis cache (article 287): cache-aside, deleted by the write path when a link
 * changes, with a 5-minute expiry as a backstop for a lost delete. Every Redis error is
 * swallowed: the caller falls through to the database, so Redis being down costs latency
 * and database load, never a failed redirect.
 */
@Component
public class LinkCache {
    private static final Logger log = LoggerFactory.getLogger(LinkCache.class);
    /** The second delete closes the replica-lag refill race from article 57. */
    static final Duration SECOND_DELETE_AFTER = Duration.ofSeconds(5);

    private final StringRedisTemplate redis;
    private final TaskScheduler scheduler;
    private final Duration ttl;
    private final Counter errors;

    public LinkCache(StringRedisTemplate redis, TaskScheduler scheduler, AppProperties props, MeterRegistry meters) {
        this.redis = redis;
        this.scheduler = scheduler;
        this.ttl = props.redisTtl();
        this.errors = meters.counter("links.redis.errors");
    }

    public Optional<CachedLink> get(String code) {
        try {
            String v = redis.opsForValue().get(key(code));
            return v == null ? Optional.empty() : Optional.of(CachedLink.parse(v));
        } catch (RuntimeException e) {
            errors.increment();
            log.debug("Redis read failed for {}: {}", code, e.toString());
            return Optional.empty();
        }
    }

    public void put(String code, CachedLink link) {
        try {
            redis.opsForValue().set(key(code), link.format(), ttl);
        } catch (RuntimeException e) {
            errors.increment();
        }
    }

    /** Called after a link is disabled, blocked, deleted or its expiry changes. */
    public void evict(String code) {
        delete(code);
        scheduler.schedule(() -> delete(code), Instant.now().plus(SECOND_DELETE_AFTER));
    }

    private void delete(String code) {
        try {
            redis.delete(key(code));
        } catch (RuntimeException e) {
            errors.increment();   // the 5-minute backstop expiry still bounds the staleness
        }
    }

    private static String key(String code) {
        return "link:" + code;
    }

    /** What the redirect path needs from a row. Tab-separated in Redis: status, expiry, URL. */
    public record CachedLink(LinkStatus status, Instant expiresAt, String longUrl) {
        static CachedLink of(Link l) {
            return new CachedLink(l.status(), l.expiresAt(), l.longUrl());
        }

        String format() {
            return status.db() + "\t" + (expiresAt == null ? "-" : expiresAt.toString()) + "\t" + longUrl;
        }

        static CachedLink parse(String v) {
            String[] p = v.split("\t", 3);
            return new CachedLink(LinkStatus.fromDb(p[0]), p[1].equals("-") ? null : Instant.parse(p[1]), p[2]);
        }
    }
}
