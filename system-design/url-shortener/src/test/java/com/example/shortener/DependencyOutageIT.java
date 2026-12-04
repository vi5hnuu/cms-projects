package com.example.shortener;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import io.micrometer.core.instrument.MeterRegistry;
import java.net.http.HttpResponse;
import java.time.Duration;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.kafka.KafkaContainer;

/**
 * Article 287: the read path depends on nothing it can do without. Redis down -> redirects come
 * from the database. Kafka down -> the click buffer fills and drops (counted); redirects don't wait.
 * Runs with its own containers, which it stops, and a click buffer of only 50 events.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = "app.click-buffer-capacity=50")
@Import(Containers.class)
@ActiveProfiles("test")
@DirtiesContext
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class DependencyOutageIT {
    @LocalServerPort int port;
    @Autowired TestClock clock;
    @Autowired MeterRegistry meters;
    @Autowired GenericContainer<?> redis;
    @Autowired KafkaContainer kafka;

    @Test
    @Order(1)
    void redirectsKeepWorkingWithRedisDown() {
        Http http = new Http(port);
        String code = http.createCode("key-42", "{\"long_url\":\"https://example.com/redis-down\"}");
        assertThat(http.get("/" + code).statusCode()).isEqualTo(301);   // fills Redis and the in-process cache

        redis.stop();
        clock.advance(Duration.ofSeconds(16));                         // the in-process entry expires
        for (int i = 0; i < 20; i++) {
            long start = System.nanoTime();
            HttpResponse<String> r = http.get("/" + code);
            assertThat(r.statusCode()).isEqualTo(301);
            assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(1));
            clock.advance(Duration.ofSeconds(16));                     // force a Redis attempt every time
        }
        assertThat(meters.counter("links.redis.errors").count()).isPositive();
        // Creating and disabling still work: the Redis delete fails and the backstop expiry covers it.
        String other = http.createCode("key-42", "{\"long_url\":\"https://example.com/redis-down-2\"}");
        assertThat(http.send("PATCH", "/v1/links/" + other, "{\"status\":\"disabled\"}", "Authorization", "Bearer key-42")
                .statusCode()).isEqualTo(200);
    }

    @Test
    @Order(2)
    void redirectsDoNotWaitForKafkaAndLostClicksAreCounted() {
        Http http = new Http(port);
        String code = http.createCode("key-42", "{\"long_url\":\"https://example.com/kafka-down\"}");
        kafka.stop();
        double droppedBefore = meters.counter("clicks.dropped").count();
        for (int i = 0; i < 300; i++) {
            long start = System.nanoTime();
            assertThat(http.get("/" + code).statusCode()).isEqualTo(301);
            assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(1));
        }
        // Every one of the 300 clicks is lost, and every loss is counted: some were refused by the
        // full buffer (capacity 50 here), the rest failed to ship. (Clicks from the previous test that
        // were still in flight when Kafka stopped are lost and counted too, hence "at least".)
        await().atMost(Duration.ofSeconds(30))
                .untilAsserted(() -> assertThat(meters.counter("clicks.dropped").count() - droppedBefore).isGreaterThanOrEqualTo(300));
    }
}
