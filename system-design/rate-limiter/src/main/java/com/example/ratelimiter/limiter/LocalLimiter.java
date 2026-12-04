package com.example.ratelimiter.limiter;

import com.example.ratelimiter.limiter.Verdict.LimitState;
import com.example.ratelimiter.rules.Descriptors;
import com.example.ratelimiter.rules.Rule;
import java.time.Clock;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Counters in this instance's memory. Used two ways: as the store for {@code ratelimit.store=local}
 * (each instance enforces the full limit on its own, like NGINX limit_req: N instances let through up
 * to N times the limit, article 271), and as the strict fallback for fail_mode: closed rules while
 * Redis is down (article 270). A toy: one lock, and idle counters are never removed.
 */
public class LocalLimiter implements Limiter {

    private final Clock clock;
    private final Map<String, LocalLimit> limits = new HashMap<>();

    public LocalLimiter(Clock clock) {
        this.clock = clock;
    }

    @Override
    public synchronized Verdict checkAll(Descriptors d, List<Rule> rules) {
        long now = clock.millis();
        List<LocalLimit> mine = rules.stream()
                .map(r -> limits.computeIfAbsent(r.name() + ":" + d.get(r.per()), k -> LocalLimit.of(r.limit())))
                .toList();
        for (int i = 0; i < rules.size(); i++) {              // phase 1: check all
            long wait = mine.get(i).waitMs(now);
            if (wait > 0) return Verdict.refused(rules, rules.get(i), wait);
        }
        List<LimitState> states = new ArrayList<>();
        for (int i = 0; i < rules.size(); i++) {              // phase 2: charge all
            long[] left = mine.get(i).charge(now);
            states.add(new LimitState(rules.get(i), left[0], left[1]));
        }
        return Verdict.allowed(rules, states);
    }
}
