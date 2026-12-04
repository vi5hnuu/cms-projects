package com.example.ratelimiter.web;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.ratelimiter.Http;
import com.example.ratelimiter.RedisSupport;
import io.micrometer.core.instrument.MeterRegistry;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** What a client sees (article 270): 429, Retry-After, RateLimit-Policy / RateLimit, a problem body. */
@Testcontainers
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
class RateLimitHttpIT {

    @Container
    @ServiceConnection(name = "redis")
    static final GenericContainer<?> REDIS = RedisSupport.redis();

    @LocalServerPort int port;
    @Autowired MeterRegistry meters;
    @Autowired JsonMapper json;
    final StringRedisTemplate redis = RedisSupport.template(REDIS);

    String url() { return "http://localhost:" + port; }

    @Test
    void theBurstIsServedWithHeadersThenA429SaysWhyAndWhen() {
        // test.yaml: free-renders burst 5, one more per 100 s; account-daily 8 per day.
        List<HttpResponse<String>> ok = new ArrayList<>();
        for (int i = 0; i < 5; i++) ok.add(Http.post(url(), "/v1/renders", "k_t1", null));
        assertThat(ok).allSatisfy(r -> assertThat(r.statusCode()).isEqualTo(200));
        var first = ok.getFirst().headers();
        assertThat(first.firstValue("RateLimit-Policy")).hasValue("\"free-renders\";q=5;w=500, \"account-daily\";q=8;w=86400");
        assertThat(first.firstValue("RateLimit").orElseThrow())
                .startsWith("\"free-renders\";a=4;w=100, \"account-daily\";a=7;w=");
        assertThat(ok.getLast().headers().firstValue("RateLimit").orElseThrow()).startsWith("\"free-renders\";a=0;w=500");

        HttpResponse<String> refused = Http.post(url(), "/v1/renders", "k_t1", null);
        assertThat(refused.statusCode()).isEqualTo(429);
        assertThat(refused.headers().firstValue("Content-Type")).hasValue("application/problem+json");
        assertThat(refused.headers().firstValue("Retry-After")).hasValue("100");   // one interval, rounded up
        assertThat(refused.headers().firstValue("RateLimit")).hasValue("\"free-renders\";a=0;w=100");
        assertThat(refused.headers().firstValue("RateLimit-Policy")).isPresent();
        JsonNode body = json.readTree(refused.body());
        assertThat(body.get("status").asInt()).isEqualTo(429);
        assertThat(body.get("rule").asString()).isEqualTo("free-renders");
        assertThat(body.get("detail").asString()).contains("Try again in 100 seconds");
        assertThat(meters.counter("ratelimit.decisions", "rule", "free-renders", "outcome", "refused").count()).isEqualTo(1);
    }

    @Test
    void theAccountLimitSumsKeysAndItsRefusalChargesNothingElse() {
        // k_t2 and k_t3 belong to acct_t2: 8 per day between them, though each key's bucket holds 5.
        for (int i = 0; i < 5; i++) assertThat(Http.post(url(), "/v1/renders", "k_t2", null).statusCode()).isEqualTo(200);
        for (int i = 0; i < 3; i++) assertThat(Http.post(url(), "/v1/renders", "k_t3", null).statusCode()).isEqualTo(200);
        String bucket = "rl:{acct_t2}:k_t3:free-renders";
        String tatBefore = redis.opsForValue().get(bucket);

        HttpResponse<String> r = Http.post(url(), "/v1/renders", "k_t3", null);
        assertThat(r.statusCode()).isEqualTo(429);
        assertThat(r.body()).contains("\"rule\":\"account-daily\"");
        long toMidnight = Duration.between(ZonedDateTime.now(ZoneOffset.UTC),
                LocalDate.now(ZoneOffset.UTC).plusDays(1).atStartOfDay(ZoneOffset.UTC)).toSeconds();
        assertThat(Long.parseLong(r.headers().firstValue("Retry-After").orElseThrow())).isBetween(toMidnight - 5, toMidnight + 5);

        assertThat(redis.opsForValue().get(bucket)).isEqualTo(tatBefore);   // k_t3's bucket not charged
        assertThat(r.headers().firstValue("RateLimit")).hasValueSatisfying(v -> assertThat(v).startsWith("\"account-daily\";a=0;w="));
    }

    @Test
    void aShadowRuleOnlyReportsWhatItWouldRefuse() {
        // Requests without a valid key match the shadow rule "anonymous" (burst 3): never refused by it.
        List<Integer> statuses = new ArrayList<>();
        for (int i = 0; i < 6; i++) statuses.add(Http.post(url(), "/v1/renders", "k_wrong", "198.51.100.23").statusCode());
        assertThat(statuses).containsOnly(401);            // the endpoint's own answer, not 429
        assertThat(meters.counter("ratelimit.shadow.would_refuse", "rule", "anonymous").count()).isEqualTo(3);
    }
}
