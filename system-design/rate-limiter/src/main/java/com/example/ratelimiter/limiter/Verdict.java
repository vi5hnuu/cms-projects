package com.example.ratelimiter.limiter;

import com.example.ratelimiter.rules.Rule;
import java.util.List;

/**
 * The decision for one request.
 *
 * @param rules     the rules that were checked (they make up RateLimit-Policy)
 * @param refusedBy the rule that refused, or null
 * @param waitMs    when refused: how long until that rule would allow one request
 * @param states    when allowed: what is left under each rule after this request
 */
public record Verdict(boolean allowed, List<Rule> rules, Rule refusedBy, long waitMs, List<LimitState> states) {

    /** @param available requests still available; windowMs: ms until the bucket is full or the window ends */
    public record LimitState(Rule rule, long available, long windowMs) {}

    public static Verdict allowed(List<Rule> rules, List<LimitState> states) {
        return new Verdict(true, rules, null, 0, states);
    }

    public static Verdict refused(List<Rule> rules, Rule refusedBy, long waitMs) {
        return new Verdict(false, rules, refusedBy, waitMs, List.of());
    }
}
