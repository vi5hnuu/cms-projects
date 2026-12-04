package com.example.ratelimiter.limiter;

import com.example.ratelimiter.rules.Descriptors;
import com.example.ratelimiter.rules.Rule;
import java.util.List;

/** Checks every given rule for one request and charges them only if all pass (article 270). */
public interface Limiter {

    /** @throws LimiterUnavailable if the counter store can't answer in time */
    Verdict checkAll(Descriptors d, List<Rule> rules);
}
