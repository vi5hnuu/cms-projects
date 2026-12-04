package com.example.ratelimiter;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * Two instances of the service, one Redis, many concurrent clients (article 271). With the shared
 * script, the clients get exactly the limit between them; when each instance counts on its own, they
 * get it once per instance.
 */
@Testcontainers
class MultiInstanceIT {

    @Container
    static final GenericContainer<?> REDIS = RedisSupport.redis();

    static ConfigurableApplicationContext start(String store) {
        List<String> props = new ArrayList<>(RedisSupport.properties(REDIS));
        props.add("server.port=0");
        props.add("ratelimit.store=" + store);
        return new SpringApplicationBuilder(RateLimiterApplication.class)
                .profiles("test").run(props.stream().map(p -> "--" + p).toArray(String[]::new));   // args beat the yml files
    }

    static String url(ConfigurableApplicationContext app) {
        return "http://localhost:" + ((WebServerApplicationContext) app).getWebServer().getPort();
    }

    /** 400 requests from 32 concurrent clients, alternating between the instances; counts per status. */
    static Map<Integer, Integer> hammer(List<String> urls, String path, String apiKey) throws Exception {
        Map<Integer, Integer> statuses = new ConcurrentHashMap<>();
        AtomicInteger next = new AtomicInteger();
        try (var pool = Executors.newFixedThreadPool(32)) {
            List<Future<?>> fs = new ArrayList<>();
            for (int c = 0; c < 32; c++) {
                fs.add(pool.submit(() -> {
                    for (int i; (i = next.getAndIncrement()) < 400; ) {
                        int status = Http.post(urls.get(i % urls.size()), path, apiKey, null).statusCode();
                        statuses.merge(status, 1, Integer::sum);
                    }
                }));
            }
            for (Future<?> f : fs) f.get();
        }
        return statuses;
    }

    @Test
    void sharedCountersGiveExactlyTheLimitAcrossInstances() throws Exception {
        try (var a = start("redis"); var b = start("redis")) {
            List<String> urls = List.of(url(a), url(b));
            // load-renders: bucket of 50 (refill 1 per 100 s); load-uploads: sliding window, 40 per day.
            assertThat(hammer(urls, "/v1/renders", "k_m1")).isEqualTo(Map.of(200, 50, 429, 350));
            assertThat(hammer(urls, "/v1/uploads", "k_m1")).isEqualTo(Map.of(200, 40, 429, 360));
            StringRedisTemplate redis = RedisSupport.template(REDIS);
            String daily = redis.keys("rl:{acct_m1}:load-daily:*").iterator().next();
            assertThat(redis.opsForValue().get(daily)).isEqualTo("90");   // only what was served
        }
    }

    @Test
    void perInstanceCountersLetThroughTheLimitOncePerInstance() throws Exception {
        try (var a = start("local"); var b = start("local")) {
            // Requests alternate, so each instance sees 200 and admits its own full burst of 50.
            assertThat(hammer(List.of(url(a), url(b)), "/v1/renders", "k_m2")).isEqualTo(Map.of(200, 100, 429, 300));
        }
    }
}
