package com.example.ratelimiter.web;

import com.example.ratelimiter.rules.Rule;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.stereotype.Component;

/** The limiter's own metrics (article 270), at /actuator/metrics/ratelimit.*. */
@Component
public class RateLimitMetrics {

    private final MeterRegistry registry;

    public RateLimitMetrics(MeterRegistry registry) {
        this.registry = registry;
    }

    /** outcome: allowed or refused. */
    public void decision(Rule rule, String outcome) {
        registry.counter("ratelimit.decisions", "rule", rule.name(), "outcome", outcome).increment();
    }

    /** A shadow rule would have refused this request; it was let through. */
    public void shadowWouldRefuse(Rule rule) {
        registry.counter("ratelimit.shadow.would_refuse", "rule", rule.name()).increment();
    }

    /** The limiter was unavailable and the request went through unchecked. */
    public void failOpen() {
        registry.counter("ratelimit.fail_open").increment();
    }

    /** The limiter was unavailable and fail_mode: closed rules were checked in local memory instead. */
    public void localFallback() {
        registry.counter("ratelimit.local_fallback").increment();
    }
}
