package com.example.shortener.redirect;

import com.example.shortener.AppProperties;
import com.example.shortener.support.ClientIp;
import com.example.shortener.support.FixedWindowLimiter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.Clock;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Scanners hunting for live codes (article 288): every 404 on the redirect host counts against
 * the client's budget (30 a minute per IP, per /64 for IPv6). A client over budget gets 429 for
 * every code until the minute ends, otherwise its hits would still be told apart from its misses.
 */
@Component
public class UnknownCodeLimitFilter extends OncePerRequestFilter {
    private final FixedWindowLimiter limiter;
    private final int limit;
    private final boolean trustForwardedFor;

    public UnknownCodeLimitFilter(Clock clock, AppProperties props) {
        this.limiter = new FixedWindowLimiter(clock);
        this.limit = props.unknownCodesPerMinute();
        this.trustForwardedFor = props.trustForwardedFor();
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String path = request.getRequestURI();
        return path.startsWith("/v1/") || path.startsWith("/internal/") || path.startsWith("/actuator");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String client = ClientIp.of(request, trustForwardedFor);
        if (limiter.exhausted(client, limit)) {
            response.setStatus(429);
            response.setHeader("Retry-After", Long.toString(limiter.secondsToReset()));
            response.setHeader("Cache-Control", "no-store");
            return;
        }
        chain.doFilter(request, response);
        if (response.getStatus() == 404) limiter.tryAcquire(client, limit);
    }
}
