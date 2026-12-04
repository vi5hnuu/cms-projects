package com.example.ratelimiter.limiter;

import com.example.ratelimiter.limiter.Verdict.LimitState;
import com.example.ratelimiter.rules.Descriptors;
import com.example.ratelimiter.rules.Limit.FixedWindow;
import com.example.ratelimiter.rules.Limit.SlidingWindow;
import com.example.ratelimiter.rules.Limit.TokenBucket;
import com.example.ratelimiter.rules.Rule;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.springframework.core.io.ClassPathResource;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;

/**
 * Counters shared by every instance, in Redis: one call of check_all.lua per request checks and charges
 * all of its limits atomically (article 271). Spring sends the script with EVALSHA and falls back to
 * EVAL after a NOSCRIPT error (script cache empty after a restart or failover).
 */
public class RedisLimiter implements Limiter {

    @SuppressWarnings("rawtypes")
    private static final RedisScript<List> CHECK_ALL =
            RedisScript.of(new ClassPathResource("scripts/check_all.lua"), List.class);

    private final StringRedisTemplate redis;
    private final Clock clock;

    public RedisLimiter(StringRedisTemplate redis, Clock clock) {
        this.redis = redis;
        this.clock = clock;
    }

    @Override
    public Verdict checkAll(Descriptors d, List<Rule> rules) {
        if (rules.isEmpty()) return Verdict.allowed(rules, List.of());
        long now = clock.millis();          // only names fixed windows; decisions use Redis's TIME
        List<String> keys = new ArrayList<>();
        List<String> args = new ArrayList<>();
        for (Rule r : rules) {
            keys.add(key(d, r, now));
            args.add(arg(r, now));
        }
        List<?> reply;
        try {
            reply = redis.execute(CHECK_ALL, keys, args.toArray());
        } catch (DataAccessException e) {   // timeout, connection refused, script error
            throw new LimiterUnavailable(e);
        }
        if (n(reply, 0) == 0) return Verdict.refused(rules, rules.get((int) n(reply, 1) - 1), n(reply, 2));
        List<LimitState> states = new ArrayList<>();
        for (int i = 0; i < rules.size(); i++) {
            states.add(new LimitState(rules.get(i), n(reply, 3 + 2 * i), n(reply, 4 + 2 * i)));
        }
        return Verdict.allowed(rules, states);
    }

    /**
     * rl:{tag}:[value:]rule[:window start]. All keys of one request share the hash tag, e.g.
     * rl:{acct_2209}:k_7f3a:free-renders and rl:{acct_2209}:account-daily:2026-11-26T00:00:00Z.
     */
    public static String key(Descriptors d, Rule r, long nowMs) {
        String tag = d.hashTag();
        String value = d.get(r.per());
        String key = "rl:{" + tag + "}:" + (value.equals(tag) ? "" : value + ":") + r.name();
        if (r.limit() instanceof FixedWindow fw) key += ":" + Instant.ofEpochSecond(windowStart(fw, nowMs));
        return key;
    }

    /** The ARGV entry for check_all.lua. */
    public static String arg(Rule r, long nowMs) {
        return switch (r.limit()) {
            case TokenBucket tb -> "gcra," + tb.intervalMs() + "," + tb.burst();
            case SlidingWindow sw -> "sliding," + sw.limit() + "," + sw.windowS() * 1000;
            case FixedWindow fw -> "window," + fw.limit() + ","
                    + Math.max(1, windowStart(fw, nowMs) + fw.windowS() - nowMs / 1000);  // TTL: to the window's end
        };
    }

    private static long windowStart(FixedWindow fw, long nowMs) {
        return nowMs / 1000 / fw.windowS() * fw.windowS();
    }

    private static long n(List<?> reply, int i) {
        return ((Number) reply.get(i)).longValue();
    }
}
