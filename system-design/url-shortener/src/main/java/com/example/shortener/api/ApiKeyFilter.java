package com.example.shortener.api;

import com.example.shortener.AppProperties;
import com.example.shortener.AppProperties.Account;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Optional;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Authenticates the management API: "Authorization: Bearer <API key>" on /v1/**, the admin key
 * on /internal/**. Runs before the idempotency filter, which stores responses per account.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 10)
public class ApiKeyFilter extends OncePerRequestFilter {
    public static final String ACCOUNT = "account";

    private final Accounts accounts;
    private final String adminKey;

    public ApiKeyFilter(Accounts accounts, AppProperties props) {
        this.accounts = accounts;
        this.adminKey = props.adminKey();
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String path = request.getRequestURI();
        return !path.startsWith("/v1/") && !path.startsWith("/internal/");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String header = request.getHeader("Authorization");
        String key = header != null && header.startsWith("Bearer ") ? header.substring(7).trim() : "";
        if (request.getRequestURI().startsWith("/internal/")) {
            if (!key.equals(adminKey)) {
                Problems.write(response, 401, "Admin key required");
                return;
            }
        } else {
            Optional<Account> account = accounts.byApiKey(key);
            if (account.isEmpty()) {
                Problems.write(response, 401, "Missing or unknown API key");
                return;
            }
            request.setAttribute(ACCOUNT, account.get());
        }
        chain.doFilter(request, response);
    }
}
