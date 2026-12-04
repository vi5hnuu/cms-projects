package com.example.ratelimiter.web;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.ratelimiter.Http;
import com.example.ratelimiter.RedisSupport;
import io.micrometer.core.instrument.MeterRegistry;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.test.context.ActiveProfiles;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * Redis stops answering (the container is paused, so calls hang until the timeout, like a failover).
 * Article 270: fail open, counted in a metric, except a security limit, which falls back to a strict
 * limit kept in the instance's own memory.
 */
@Testcontainers
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, properties = "spring.data.redis.timeout=300ms")
@ActiveProfiles("test")
class LimiterDownIT {

    @Container
    @ServiceConnection(name = "redis")
    static final GenericContainer<?> REDIS = RedisSupport.redis();

    @LocalServerPort int port;
    @Autowired MeterRegistry meters;

    String url() { return "http://localhost:" + port; }

    void pauseRedis() {
        DockerClientFactory.instance().client().pauseContainerCmd(REDIS.getContainerId()).exec();
    }

    @AfterEach
    void unpauseRedis() {
        var docker = DockerClientFactory.instance().client();
        if (Boolean.TRUE.equals(docker.inspectContainerCmd(REDIS.getContainerId()).exec().getState().getPaused())) {
            docker.unpauseContainerCmd(REDIS.getContainerId()).exec();
        }
    }

    @Test
    void rendersFailOpenAndSignInFallsBackToAStrictLocalLimit() {
        assertThat(Http.post(url(), "/v1/renders", "k_down", null).headers().firstValue("RateLimit")).isPresent();
        double failOpen = meters.counter("ratelimit.fail_open").count();
        double fallback = meters.counter("ratelimit.local_fallback").count();
        pauseRedis();

        // free-renders allows a burst of 5; with Redis gone, all 10 go through, unchecked.
        List<HttpResponse<String>> renders = new ArrayList<>();
        for (int i = 0; i < 10; i++) renders.add(Http.post(url(), "/v1/renders", "k_down", null));
        assertThat(renders).allSatisfy(r -> {
            assertThat(r.statusCode()).isEqualTo(200);
            assertThat(r.headers().firstValue("RateLimit")).isEmpty();   // nothing was checked
        });
        assertThat(meters.counter("ratelimit.fail_open").count() - failOpen).isEqualTo(10);

        // sign-in (fail_mode: closed, burst 3): still limited, by this instance alone.
        List<Integer> signIns = new ArrayList<>();
        for (int i = 0; i < 6; i++) signIns.add(Http.post(url(), "/v1/sign-in", null, "203.0.113.9").statusCode());
        assertThat(signIns).containsExactly(200, 200, 200, 429, 429, 429);
        assertThat(meters.counter("ratelimit.local_fallback").count() - fallback).isEqualTo(6);
        assertThat(meters.counter("ratelimit.fail_open").count() - failOpen).isEqualTo(10);   // sign-in never failed open
    }

    @Test
    void decisionsComeFromRedisAgainOnceItAnswers() {
        pauseRedis();
        assertThat(Http.post(url(), "/v1/sign-in", null, "203.0.113.10").statusCode()).isEqualTo(200);
        unpauseRedis();
        // Poll: the first calls after the pause may still time out while the connection catches up.
        HttpResponse<String> r = null;
        for (int i = 0; i < 50; i++) {
            r = Http.post(url(), "/v1/sign-in", null, "203.0.113.11");
            if (r.headers().firstValue("RateLimit").isPresent()) break;
        }
        assertThat(r.headers().firstValue("RateLimit")).hasValueSatisfying(v -> assertThat(v).startsWith("\"sign-in\";a="));
    }
}
