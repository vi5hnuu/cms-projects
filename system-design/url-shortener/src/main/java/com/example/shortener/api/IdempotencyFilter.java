package com.example.shortener.api;

import com.example.shortener.AppProperties.Account;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.util.HexFormat;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.ContentCachingResponseWrapper;

/**
 * Idempotency-Key on POST /v1/links and /v1/links:batch (article 42): the first request with a
 * key claims it in the database; its response is stored; a retry within 24 hours gets the stored
 * response instead of creating a second link. Same key with a different body: 422. Same key while
 * the first request is still running: 409. Server errors and 429s are not stored, so the client
 * can retry them with the same key.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 20)
public class IdempotencyFilter extends OncePerRequestFilter {
    static final Duration KEEP = Duration.ofHours(24);
    private static final int MAX_BODY = 10 * 1024 * 1024;

    private final JdbcClient db;
    private final Clock clock;

    public IdempotencyFilter(JdbcClient db, Clock clock) {
        this.db = db;
        this.clock = clock;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String path = request.getRequestURI();
        return !request.getMethod().equals("POST") || request.getHeader("Idempotency-Key") == null
                || !(path.equals("/v1/links") || path.equals("/v1/links:batch"));
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        Account account = (Account) request.getAttribute(ApiKeyFilter.ACCOUNT);
        String key = request.getHeader("Idempotency-Key");
        byte[] body = request.getInputStream().readNBytes(MAX_BODY + 1);
        if (body.length > MAX_BODY) {
            Problems.write(response, 413, "Request body too large");
            return;
        }
        String requestHash = sha256(request.getRequestURI() + "\n" + new String(body, StandardCharsets.UTF_8));

        if (!claim(account.ownerId(), key, requestHash)) {
            replay(account.ownerId(), key, requestHash, response);
            return;
        }
        ContentCachingResponseWrapper captured = new ContentCachingResponseWrapper(response);
        try {
            chain.doFilter(new CachedBodyRequest(request, body), captured);
        } finally {
            int status = captured.getStatus();
            if (status < 500 && status != 429) {
                db.sql("""
                        UPDATE idempotency_keys SET status = :status, location = :location, body = :body
                        WHERE owner_id = :owner AND idem_key = :key""")
                        .param("status", status)
                        .param("location", captured.getHeader("Location"))
                        .param("body", new String(captured.getContentAsByteArray(), StandardCharsets.UTF_8))
                        .param("owner", account.ownerId()).param("key", key).update();
            } else {
                db.sql("DELETE FROM idempotency_keys WHERE owner_id = :owner AND idem_key = :key")
                        .param("owner", account.ownerId()).param("key", key).update();
            }
            captured.copyBodyToResponse();
        }
    }

    /** True if this request now owns the key (new, or the old entry is past 24 hours). */
    private boolean claim(long owner, String key, String requestHash) {
        return db.sql("""
                INSERT INTO idempotency_keys (owner_id, idem_key, request_hash, created_at)
                VALUES (:owner, :key, :hash, :now)
                ON CONFLICT (owner_id, idem_key) DO UPDATE
                  SET request_hash = EXCLUDED.request_hash, status = NULL, location = NULL, body = NULL,
                      created_at = EXCLUDED.created_at
                  WHERE idempotency_keys.created_at < :cutoff
                RETURNING 1""")
                .param("owner", owner).param("key", key).param("hash", requestHash)
                .param("now", Timestamp.from(clock.instant()))
                .param("cutoff", Timestamp.from(clock.instant().minus(KEEP)))
                .query(Integer.class).optional().isPresent();
    }

    private void replay(long owner, String key, String requestHash, HttpServletResponse response) throws IOException {
        record Stored(String hash, Integer status, String location, String body) {}
        Stored s = db.sql("SELECT request_hash, status, location, body FROM idempotency_keys WHERE owner_id = :owner AND idem_key = :key")
                .param("owner", owner).param("key", key)
                .query((rs, n) -> new Stored(rs.getString(1), (Integer) rs.getObject(2), rs.getString(3), rs.getString(4)))
                .single();
        if (!s.hash().equals(requestHash)) {
            Problems.write(response, 422, "Idempotency-Key was already used with a different request");
        } else if (s.status() == null) {
            Problems.write(response, 409, "A request with this Idempotency-Key is still in progress");
        } else {
            response.setStatus(s.status());
            response.setHeader("Idempotent-Replayed", "true");
            if (s.location() != null) response.setHeader("Location", s.location());
            response.setContentType(s.status() < 300 ? "application/json" : "application/problem+json");
            response.getWriter().write(s.body());
        }
    }

    @Scheduled(fixedDelay = 3_600_000)
    void forgetOldKeys() {
        db.sql("DELETE FROM idempotency_keys WHERE created_at < :cutoff")
                .param("cutoff", Timestamp.from(clock.instant().minus(KEEP))).update();
    }

    private static String sha256(String s) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Lets the controller read the body this filter already consumed. */
    private static final class CachedBodyRequest extends HttpServletRequestWrapper {
        private final byte[] body;

        CachedBodyRequest(HttpServletRequest request, byte[] body) {
            super(request);
            this.body = body;
        }

        @Override
        public ServletInputStream getInputStream() {
            ByteArrayInputStream in = new ByteArrayInputStream(body);
            return new ServletInputStream() {
                @Override public int read() { return in.read(); }
                @Override public int read(byte[] b, int off, int len) { return in.read(b, off, len); }
                @Override public boolean isFinished() { return in.available() == 0; }
                @Override public boolean isReady() { return true; }
                @Override public void setReadListener(ReadListener listener) { throw new UnsupportedOperationException(); }
            };
        }

        @Override
        public BufferedReader getReader() {
            return new BufferedReader(new InputStreamReader(getInputStream(), StandardCharsets.UTF_8));
        }
    }
}
