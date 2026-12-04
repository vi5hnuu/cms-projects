package com.example.shortener;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.shortener.codes.Base62;
import com.example.shortener.codes.CodePermutation;
import io.micrometer.core.instrument.MeterRegistry;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import tools.jackson.databind.JsonNode;

/** The API contract of article 286 and the redirect answers of article 287, against real PostgreSQL, Redis and Kafka. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(Containers.class)
@ActiveProfiles("test")
class ShortenerIT {
    static final String LONG_URL = "https://shop.example.com/sale/winter?utm_source=sms&utm_campaign=nov";

    @LocalServerPort int port;
    @Autowired TestClock clock;
    @Autowired JdbcClient db;
    @Autowired MeterRegistry meters;
    @Autowired CodePermutation codes;
    Http http;

    @BeforeEach
    void setUp() {
        http = new Http(port);
    }

    @Test
    void createdLinkRedirectsWith301AndAShortPrivateCacheLifetime() {
        HttpResponse<String> created = http.create("key-42", "{\"long_url\":\"" + LONG_URL + "\"}");
        assertThat(created.statusCode()).isEqualTo(201);
        JsonNode body = http.json(created);
        String code = body.get("code").asString();
        assertThat(Base62.isGeneratedShape(code)).isTrue();
        assertThat(created.headers().firstValue("Location")).hasValue("/v1/links/" + code);
        assertThat(body.get("short_url").asString()).isEqualTo("https://s.example.net/" + code);
        assertThat(body.get("status").asString()).isEqualTo("active");

        // Read-your-writes: the creator's first click works at once.
        HttpResponse<String> r = http.get("/" + code);
        assertThat(r.statusCode()).isEqualTo(301);
        assertThat(r.headers().firstValue("Location")).hasValue(LONG_URL);
        assertThat(r.headers().firstValue("Cache-Control")).hasValue("max-age=30, private");

        HttpResponse<String> head = http.send("HEAD", "/" + code, null);
        assertThat(head.statusCode()).isEqualTo(301);
        assertThat(head.headers().firstValue("Location")).hasValue(LONG_URL);
    }

    @Test
    void generatedCodesAreNotSequential() {
        String a = http.createCode("key-42", "{\"long_url\":\"https://example.com/a\"}");
        String b = http.createCode("key-42", "{\"long_url\":\"https://example.com/b\"}");
        // Consecutive IDs, unrelated codes; each decodes back to its ID.
        long idA = codes.unpermute(Base62.decode(a));
        long idB = codes.unpermute(Base62.decode(b));
        assertThat(idB).isEqualTo(idA + 1);
        assertThat(a.substring(0, 6)).isNotEqualTo(b.substring(0, 6));
    }

    @Test
    void codeThatWasNeverIssuedIs404WithoutAnyLookup() {
        // A well-formed 8-character code whose ID nobody has claimed yet.
        String neverIssued = Base62.encode(codes.permute(1_000_000_000L), 8);
        double filtered = lookups("filter");
        double dbMisses = lookups("miss");
        HttpResponse<String> r = http.get("/" + neverIssued, "X-Forwarded-For", "192.0.2.10");
        assertThat(r.statusCode()).isEqualTo(404);
        assertThat(r.headers().firstValue("Cache-Control")).hasValue("no-store");
        assertThat(lookups("filter")).isEqualTo(filtered + 1);
        assertThat(lookups("miss")).isEqualTo(dbMisses);           // the database was not asked

        // An alias-shaped code has to be looked up; it is still 404 no-store.
        HttpResponse<String> alias = http.get("/no-such-alias", "X-Forwarded-For", "192.0.2.10");
        assertThat(alias.statusCode()).isEqualTo(404);
        assertThat(lookups("miss")).isEqualTo(dbMisses + 1);
    }

    @Test
    void deletedAndExpiredLinksAnswer410AndKeepTheirRows() {
        String code = http.createCode("key-42", "{\"long_url\":\"https://example.com/to-delete\"}");
        assertThat(http.send("DELETE", "/v1/links/" + code, null, "Authorization", "Bearer key-42").statusCode()).isEqualTo(204);
        clock.advance(Duration.ofSeconds(16));                      // past the in-process cache lifetime
        HttpResponse<String> r = http.get("/" + code);
        assertThat(r.statusCode()).isEqualTo(410);
        assertThat(r.headers().firstValue("Cache-Control")).hasValue("no-store");
        assertThat(db.sql("SELECT status FROM links WHERE code = :c").param("c", code).query(String.class).single())
                .isEqualTo("deleted");

        String expiring = http.createCode("key-42",
                "{\"long_url\":\"https://example.com/sale\",\"expires_at\":\"" + clock.instant().plus(Duration.ofHours(1)) + "\"}");
        assertThat(http.get("/" + expiring).statusCode()).isEqualTo(301);
        clock.advance(Duration.ofHours(1).plusSeconds(1));
        assertThat(http.get("/" + expiring).statusCode()).isEqualTo(410);
    }

    @Test
    void disabledLinkStopsRedirectingWithinTheInProcessCacheLifetime() {
        String code = http.createCode("key-42", "{\"long_url\":\"https://example.com/campaign\"}");
        assertThat(http.get("/" + code).statusCode()).isEqualTo(301);   // now in the in-process cache

        HttpResponse<String> patched = http.send("PATCH", "/v1/links/" + code, "{\"status\":\"disabled\"}",
                "Authorization", "Bearer key-42");
        assertThat(patched.statusCode()).isEqualTo(200);
        assertThat(http.json(patched).get("status").asString()).isEqualTo("disabled");

        // Redis was cleared at once, but this server's in-process entry lives up to 15 s.
        clock.advance(Duration.ofSeconds(14));
        assertThat(http.get("/" + code).statusCode()).isEqualTo(301);
        clock.advance(Duration.ofSeconds(2));
        assertThat(http.get("/" + code).statusCode()).isEqualTo(410);

        // Re-enable: a disabled link can come back, which is why 410 was sent with no-store.
        http.send("PATCH", "/v1/links/" + code, "{\"status\":\"active\"}", "Authorization", "Bearer key-42");
        clock.advance(Duration.ofSeconds(16));
        assertThat(http.get("/" + code).statusCode()).isEqualTo(301);
    }

    @Test
    void blockedLinkShowsAWarningPageAndTheOwnerCannotUnblockIt() {
        String code = http.createCode("key-42", "{\"long_url\":\"https://compromised.example.com/login\"}");
        assertThat(http.send("POST", "/internal/v1/links/" + code + "/block", null,
                "Authorization", "Bearer demo-admin-key").statusCode()).isEqualTo(204);
        clock.advance(Duration.ofSeconds(16));
        HttpResponse<String> r = http.get("/" + code);
        assertThat(r.statusCode()).isEqualTo(200);
        assertThat(r.headers().firstValue("Cache-Control")).hasValue("no-store");
        assertThat(r.headers().firstValue("Location")).isEmpty();
        assertThat(r.body()).contains("This link was blocked").doesNotContain("compromised.example.com");

        HttpResponse<String> unblock = http.send("PATCH", "/v1/links/" + code, "{\"status\":\"active\"}",
                "Authorization", "Bearer key-42");
        assertThat(unblock.statusCode()).isEqualTo(409);
    }

    @Test
    void aliasesAreCheckedAndTakenOnesGive409IncludingCaseVariants() {
        assertThat(http.create("key-42", "{\"long_url\":\"https://cafe.example.org/menu.pdf\",\"alias\":\"spring-menu\"}").statusCode())
                .isEqualTo(201);
        assertThat(http.get("/spring-menu").statusCode()).isEqualTo(301);

        HttpResponse<String> taken = http.create("key-77", "{\"long_url\":\"https://other.example.com/\",\"alias\":\"spring-menu\"}");
        assertThat(taken.statusCode()).isEqualTo(409);
        assertThat(taken.headers().firstValue("Content-Type")).hasValue("application/problem+json");
        assertThat(http.create("key-77", "{\"long_url\":\"https://other.example.com/\",\"alias\":\"Spring-Menu\"}").statusCode())
                .isEqualTo(409);
        // The generated-code shape and reserved words are refused before the database is asked.
        assertThat(http.create("key-77", "{\"long_url\":\"https://other.example.com/\",\"alias\":\"sale2027\"}").statusCode())
                .isEqualTo(400);
        assertThat(http.create("key-77", "{\"long_url\":\"https://other.example.com/\",\"alias\":\"help\"}").statusCode())
                .isEqualTo(400);
    }

    @Test
    void badAndUnsafeUrlsAreRefused() {
        assertThat(http.create("key-42", "{\"long_url\":\"javascript:alert(1)\"}").statusCode()).isEqualTo(400);
        assertThat(http.create("key-42", "{\"long_url\":\"https://example.com/" + "a".repeat(8_000) + "\"}").statusCode()).isEqualTo(400);
        HttpResponse<String> unsafe = http.create("key-42", "{\"long_url\":\"https://login.phish.example.org/account\"}");
        assertThat(unsafe.statusCode()).isEqualTo(422);
        assertThat(http.json(unsafe).get("status").asInt()).isEqualTo(422);
        assertThat(http.create("no-such-key", "{\"long_url\":\"https://example.com/\"}").statusCode()).isEqualTo(401);
    }

    @Test
    void retryWithTheSameIdempotencyKeyGetsTheFirstResponseAndCreatesNothing() {
        String body = "{\"long_url\":\"https://example.com/idempotent-" + System.nanoTime() + "\"}";
        HttpResponse<String> first = http.create("key-42", body, "Idempotency-Key", "4f1c2a9e-8b7d-4c3e-9a51-0d6e2f7b1c88");
        HttpResponse<String> retry = http.create("key-42", body, "Idempotency-Key", "4f1c2a9e-8b7d-4c3e-9a51-0d6e2f7b1c88");
        assertThat(first.statusCode()).isEqualTo(201);
        assertThat(retry.statusCode()).isEqualTo(201);
        assertThat(retry.headers().firstValue("Idempotent-Replayed")).hasValue("true");
        assertThat(http.json(retry).get("code").asString()).isEqualTo(http.json(first).get("code").asString());
        assertThat(retry.headers().firstValue("Location")).isEqualTo(first.headers().firstValue("Location"));
        String url = http.json(first).get("long_url").asString();
        assertThat(db.sql("SELECT count(*) FROM links WHERE long_url = :u").param("u", url).query(Long.class).single()).isEqualTo(1);

        // Same key, different request: refused rather than silently answered with the old link.
        HttpResponse<String> misuse = http.create("key-42", "{\"long_url\":\"https://example.com/other\"}",
                "Idempotency-Key", "4f1c2a9e-8b7d-4c3e-9a51-0d6e2f7b1c88");
        assertThat(misuse.statusCode()).isEqualTo(422);

        // The same key from another account is a different key.
        assertThat(http.create("key-77", body, "Idempotency-Key", "4f1c2a9e-8b7d-4c3e-9a51-0d6e2f7b1c88").statusCode()).isEqualTo(201);
    }

    @Test
    void otherAccountsCannotSeeOrChangeALink() {
        String code = http.createCode("key-42", "{\"long_url\":\"https://example.com/private-dashboard\"}");
        assertThat(http.get("/v1/links/" + code, "Authorization", "Bearer key-42").statusCode()).isEqualTo(200);
        assertThat(http.get("/v1/links/" + code, "Authorization", "Bearer key-77").statusCode()).isEqualTo(404);
        assertThat(http.send("PATCH", "/v1/links/" + code, "{\"status\":\"disabled\"}", "Authorization", "Bearer key-77")
                .statusCode()).isEqualTo(404);
        assertThat(http.send("DELETE", "/v1/links/" + code, null, "Authorization", "Bearer key-77").statusCode()).isEqualTo(404);
        assertThat(http.get("/v1/links/" + code + "/clicks", "Authorization", "Bearer key-77").statusCode()).isEqualTo(404);
    }

    @Test
    void listIsNewestFirstAndTheCursorNeverRepeatsOrSkips() {
        List<String> made = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            clock.advance(Duration.ofSeconds(1));
            made.add(http.createCode("key-77", "{\"long_url\":\"https://example.com/list-" + i + "\"}"));
        }
        List<String> seen = new ArrayList<>();
        String cursor = null;
        do {
            JsonNode page = http.json(http.get("/v1/links?limit=2" + (cursor == null ? "" : "&cursor=" + cursor),
                    "Authorization", "Bearer key-77"));
            page.get("links").forEach(l -> seen.add(l.get("code").asString()));
            cursor = page.has("next_cursor") ? page.get("next_cursor").asString() : null;
            if (seen.size() == 2) {   // a link created between pages must not shift what comes next
                clock.advance(Duration.ofSeconds(1));
                http.createCode("key-77", "{\"long_url\":\"https://example.com/list-new\"}");
            }
        } while (cursor != null);
        List<String> newestFirst = made.reversed();
        assertThat(seen).containsSubsequence(newestFirst).doesNotHaveDuplicates();
        assertThat(seen.subList(0, 5)).isEqualTo(newestFirst);
    }

    @Test
    void batchAnswersEachItemOnItsOwn() {
        HttpResponse<String> r = http.send("POST", "/v1/links:batch", """
                {"links": [
                  {"long_url": "https://example.com/batch-ok"},
                  {"long_url": "ftp://example.com/nope"},
                  {"long_url": "https://example.com/x", "alias": "batch-alias"},
                  {"long_url": "https://example.com/y", "alias": "batch-alias"}
                ]}""", "Authorization", "Bearer key-42");
        assertThat(r.statusCode()).isEqualTo(200);
        List<Integer> statuses = new ArrayList<>();
        http.json(r).get("results").forEach(item -> statuses.add(item.get("status").asInt()));
        assertThat(statuses).containsExactly(201, 400, 201, 409);
    }

    @Test
    void accountOverItsCreationLimitGets429WithRetryAfter() {
        for (int i = 0; i < 3; i++) {
            assertThat(http.create("key-99", "{\"long_url\":\"https://example.com/limit-" + i + "\"}").statusCode()).isEqualTo(201);
        }
        HttpResponse<String> limited = http.create("key-99", "{\"long_url\":\"https://example.com/limit-3\"}");
        assertThat(limited.statusCode()).isEqualTo(429);
        assertThat(limited.headers().firstValue("Retry-After")).isPresent();
        clock.advance(Duration.ofSeconds(Long.parseLong(limited.headers().firstValue("Retry-After").orElseThrow())));
        assertThat(http.create("key-99", "{\"long_url\":\"https://example.com/limit-4\"}").statusCode()).isEqualTo(201);
    }

    @Test
    void clientGuessingCodesIsCutOffAfter30UnknownCodesAMinute() {
        String live = http.createCode("key-42", "{\"long_url\":\"https://example.com/live\"}");
        String scanner = "198.51.100.23";
        for (int i = 0; i < 30; i++) {
            assertThat(http.get("/guess-" + i, "X-Forwarded-For", scanner).statusCode()).isEqualTo(404);
        }
        HttpResponse<String> cut = http.get("/guess-30", "X-Forwarded-For", scanner);
        assertThat(cut.statusCode()).isEqualTo(429);
        assertThat(cut.headers().firstValue("Retry-After")).isPresent();
        // Even a live code: otherwise the scanner could still tell hits from misses.
        assertThat(http.get("/" + live, "X-Forwarded-For", scanner).statusCode()).isEqualTo(429);
        assertThat(http.get("/" + live, "X-Forwarded-For", "198.51.100.24").statusCode()).isEqualTo(301);

        clock.advance(Duration.ofMinutes(1));
        assertThat(http.get("/" + live, "X-Forwarded-For", scanner).statusCode()).isEqualTo(301);
    }

    @Test
    void hotLinkIsLoadedOncePerCacheLifetimeNotOncePerClick() throws Exception {
        String code = http.createCode("key-42", "{\"long_url\":\"https://example.com/viral\"}");
        double db0 = lookups("db"), redis0 = lookups("redis");
        assertThat(burst(code, 200)).containsOnly(301);
        assertThat(lookups("db") - db0).isEqualTo(1);      // one request loaded it; 199 waited or hit the cache
        assertThat(lookups("redis") - redis0).isZero();

        clock.advance(Duration.ofSeconds(16));              // the in-process entry expires
        assertThat(burst(code, 200)).containsOnly(301);
        assertThat(lookups("redis") - redis0).isEqualTo(1); // refreshed from Redis, once
        assertThat(lookups("db") - db0).isEqualTo(1);
    }

    private List<Integer> burst(String code, int n) throws Exception {
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<Integer>> calls = new ArrayList<>();
            for (int i = 0; i < n; i++) calls.add(pool.submit(() -> http.get("/" + code).statusCode()));
            List<Integer> statuses = new ArrayList<>();
            for (Future<Integer> f : calls) statuses.add(f.get());
            return statuses;
        }
    }

    private double lookups(String source) {
        var c = meters.find("links.lookup").tag("source", source).counter();
        return c == null ? 0 : c.count();
    }
}
