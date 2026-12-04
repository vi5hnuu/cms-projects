package com.example.ratelimiter.rules;

import java.util.Map;

/**
 * One rule from the rules file.
 *
 * @param match    descriptor values a request must have for the rule to apply
 * @param per      which descriptor the counter is kept per: key, account or ip64
 * @param shadow   count and report "would refuse", but never refuse (article 270)
 * @param failMode what happens when the shared store is down: OPEN lets requests through,
 *                 CLOSED falls back to a strict limit counted in this instance's memory
 */
public record Rule(String name, Map<String, String> match, String per, Limit limit, boolean shadow, FailMode failMode) {

    public enum FailMode { OPEN, CLOSED }

    public boolean matches(Descriptors d) {
        return match.entrySet().stream().allMatch(e -> e.getValue().equals(d.get(e.getKey())))
                && d.get(per) != null;                     // can't count per a value we don't have
    }
}
