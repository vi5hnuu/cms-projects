package com.example.ratelimiter.web;

import static java.util.stream.Collectors.joining;

import com.example.ratelimiter.limiter.Limiter;
import com.example.ratelimiter.limiter.LimiterUnavailable;
import com.example.ratelimiter.limiter.LocalLimiter;
import com.example.ratelimiter.limiter.Verdict;
import com.example.ratelimiter.rules.Descriptors;
import com.example.ratelimiter.rules.Rule;
import com.example.ratelimiter.rules.Rule.FailMode;
import com.example.ratelimiter.rules.RuleSet;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import tools.jackson.databind.json.JsonMapper;

/** The rate-limiting middleware in front of every /v1 endpoint: the request path of article 270. */
@Component
public class RateLimitFilter extends OncePerRequestFilter {

    public static final String DESCRIPTORS = "ratelimit.descriptors";

    private final DescriptorResolver descriptors;
    private final RuleSet ruleSet;
    private final Limiter limiter;
    private final LocalLimiter localFallback;
    private final RateLimitMetrics metrics;
    private final JsonMapper json;

    public RateLimitFilter(DescriptorResolver descriptors, RuleSet ruleSet, Limiter limiter, Clock clock,
                           RateLimitMetrics metrics, JsonMapper json) {
        this.descriptors = descriptors;
        this.ruleSet = ruleSet;
        this.limiter = limiter;
        this.localFallback = new LocalLimiter(clock);
        this.metrics = metrics;
        this.json = json;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !request.getRequestURI().startsWith("/v1/");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        Descriptors d = descriptors.of(request);                // plan, account, key, endpoint, ip64
        request.setAttribute(DESCRIPTORS, d);
        List<Rule> rules = ruleSet.match(d);                    // every rule that applies
        Verdict verdict;
        try {
            verdict = limiter.checkAll(d, enforced(rules));     // one Lua call, 20 ms timeout
        } catch (LimiterUnavailable e) {
            verdict = whenLimiterDown(d, rules);                // fail open, or a strict local limit
        }
        if (!verdict.allowed()) {
            tooManyRequests(response, verdict);                 // 429 + Retry-After + headers + body
            return;
        }
        verdict.rules().forEach(r -> metrics.decision(r, "allowed"));
        checkShadowRules(d, rules);
        addRateLimitHeaders(response, verdict);
        chain.doFilter(request, response);
    }

    private static List<Rule> enforced(List<Rule> rules) {
        return rules.stream().filter(r -> !r.shadow()).toList();
    }

    /** Fail open, except rules marked fail_mode: closed (sign-in), which a strict local limit enforces. */
    private Verdict whenLimiterDown(Descriptors d, List<Rule> rules) {
        List<Rule> closed = enforced(rules).stream().filter(r -> r.failMode() == FailMode.CLOSED).toList();
        if (closed.isEmpty()) {
            metrics.failOpen();
            return Verdict.allowed(List.of(), List.of());      // unchecked: no RateLimit headers
        }
        metrics.localFallback();
        return localFallback.checkAll(d, closed);
    }

    /** Shadow rules are checked and charged, but only reported (article 270): "would have refused". */
    private void checkShadowRules(Descriptors d, List<Rule> rules) {
        List<Rule> shadow = rules.stream().filter(Rule::shadow).toList();
        if (shadow.isEmpty()) return;
        try {
            Verdict v = limiter.checkAll(d, shadow);
            if (!v.allowed()) metrics.shadowWouldRefuse(v.refusedBy());
        } catch (LimiterUnavailable e) {
            // a shadow rule never affects a request, not even by failing
        }
    }

    private void tooManyRequests(HttpServletResponse response, Verdict v) throws IOException {
        metrics.decision(v.refusedBy(), "refused");
        long seconds = seconds(v.waitMs());
        response.setStatus(429);
        response.setContentType("application/problem+json");
        response.setHeader("Retry-After", String.valueOf(seconds));
        addRateLimitHeaders(response, v);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("type", "https://docs.example.com/errors/rate-limited");
        body.put("title", "Rate limit reached");
        body.put("status", 429);
        body.put("detail", "Rule %s allows %s per %s. Try again in %d second%s.".formatted(v.refusedBy().name(),
                v.refusedBy().limit().describe(), v.refusedBy().per(), seconds, seconds == 1 ? "" : "s"));
        body.put("rule", v.refusedBy().name());
        response.getOutputStream().write(json.writeValueAsBytes(body));   // bytes: no charset parameter added
    }

    /**
     * RateLimit-Policy and RateLimit as in draft-ietf-httpapi-ratelimit-headers-12: the policies that
     * apply ({@code q} quota, {@code w} window in seconds) and, for each, what is available ({@code a}).
     * A refusal reports only the refusing rule, with nothing available until Retry-After.
     */
    static void addRateLimitHeaders(HttpServletResponse response, Verdict v) {
        if (v.rules().isEmpty()) return;
        response.setHeader("RateLimit-Policy", v.rules().stream()
                .map(r -> "\"%s\";q=%d;w=%d".formatted(r.name(), r.limit().quota(), r.limit().windowSeconds()))
                .collect(joining(", ")));
        String available = v.allowed()
                ? v.states().stream()
                        .map(s -> "\"%s\";a=%d;w=%d".formatted(s.rule().name(), Math.max(0, s.available()), seconds(s.windowMs())))
                        .collect(joining(", "))
                : "\"%s\";a=0;w=%d".formatted(v.refusedBy().name(), seconds(v.waitMs()));
        response.setHeader("RateLimit", available);
    }

    /** Whole seconds, rounded up: Retry-After and w can't express fractions, and 0 would invite a retry storm. */
    private static long seconds(long ms) {
        return Math.max(1, Math.ceilDiv(ms, 1000));
    }
}
