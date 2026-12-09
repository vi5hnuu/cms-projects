package com.example.scheduler;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.scheduler.MissedPolicy.Missed;
import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/** Push delivery with retries (article 360, deep dive 4) against a real HTTP endpoint started by the test. */
class WebhookDispatchIT extends IntegrationTest {
    @Autowired WebhookDispatcher dispatcher;

    HttpServer endpoint;
    final ConcurrentLinkedQueue<Integer> answers = new ConcurrentLinkedQueue<>();   // next status codes to return
    final ConcurrentLinkedQueue<Headers> calls = new ConcurrentLinkedQueue<>();
    final ConcurrentLinkedQueue<String> bodies = new ConcurrentLinkedQueue<>();

    @BeforeEach
    void startEndpoint() throws Exception {
        endpoint = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        endpoint.createContext("/hook", exchange -> {
            calls.add(exchange.getRequestHeaders());
            bodies.add(new String(exchange.getRequestBody().readAllBytes()));
            Integer status = answers.poll();
            exchange.sendResponseHeaders(status == null ? 200 : status, -1);
            exchange.close();
        });
        endpoint.start();
    }

    @AfterEach
    void stopEndpoint() {
        endpoint.stop(0);
    }

    String dueWebhookRun(String url) {
        Instant due = dbNow().minusSeconds(5).truncatedTo(ChronoUnit.SECONDS);
        schedules.create(null, ZoneId.of("UTC"), url, null, "{\"format\": \"csv\"}", Missed.LATEST, due);
        return fireAllShards().getFirst();
    }

    String hookUrl() {
        return "http://127.0.0.1:" + endpoint.getAddress().getPort() + "/hook";
    }

    void retryWaitIsOver(String runId) {
        db.sql("UPDATE runs SET next_attempt_at = now() WHERE run_id = ?").param(runId).update();
    }

    Duration retryWait(String runId) {
        return Duration.between(dbNow(), db.sql("SELECT next_attempt_at FROM runs WHERE run_id = ?")
            .param(runId).query(java.sql.Timestamp.class).single().toInstant());
    }

    @Test
    void aSuccessfulCallCarriesTheRunHeadersAndPayload() {
        String runId = dueWebhookRun(hookUrl());
        dispatcher.dispatchDue();

        Headers h = calls.poll();
        assertThat(h.getFirst("Scheduler-Run-Id")).isEqualTo(runId);
        assertThat(h.getFirst("Scheduler-Attempt")).isEqualTo("1");
        assertThat(h.getFirst("Scheduler-Scheduled-For")).isEqualTo(runId.substring(runId.indexOf('@') + 1));
        assertThat(bodies.poll()).isEqualTo("{\"format\": \"csv\"}");
        assertThat(state(runId)).isEqualTo("succeeded");
    }

    @Test
    void a503IsRetriedAfterTheBackoffWithTheSameRunId() {
        answers.add(503);
        String runId = dueWebhookRun(hookUrl());

        dispatcher.dispatchDue();
        assertThat(state(runId)).isEqualTo("ready");
        assertThat(retryWait(runId)).isBetween(Duration.ofSeconds(7), Duration.ofSeconds(12));  // 10 s +-20%
        dispatcher.dispatchDue();
        assertThat(calls).hasSize(1);                         // still waiting: not called again yet

        retryWaitIsOver(runId);
        dispatcher.dispatchDue();
        List<Headers> both = List.copyOf(calls);
        assertThat(both).hasSize(2);
        assertThat(both.get(1).getFirst("Scheduler-Run-Id")).isEqualTo(runId);
        assertThat(both.get(1).getFirst("Scheduler-Attempt")).isEqualTo("2");
        assertThat(state(runId)).isEqualTo("succeeded");
    }

    @Test
    void anEndpointThatKeepsFailingEndsDeadAfterSixAttemptsWithGrowingWaits() {
        for (int i = 0; i < 10; i++) {
            answers.add(500);
        }
        String runId = dueWebhookRun(hookUrl());
        long[] expected = {10, 40, 160, 640, 2_560};
        for (int attempt = 1; attempt <= RetryPolicy.MAX_ATTEMPTS; attempt++) {
            dispatcher.dispatchDue();
            if (attempt < RetryPolicy.MAX_ATTEMPTS) {
                Duration wait = retryWait(runId);
                assertThat(wait.toSeconds()).isBetween(expected[attempt - 1] * 8 / 10 - 1, expected[attempt - 1] * 12 / 10);
                retryWaitIsOver(runId);
            }
        }
        assertThat(calls).hasSize(6);
        assertThat(state(runId)).isEqualTo("dead");
    }

    @Test
    void aClientErrorIsDeadAtOnce() {
        answers.add(404);
        String runId = dueWebhookRun(hookUrl());
        dispatcher.dispatchDue();
        assertThat(state(runId)).isEqualTo("dead");
        assertThat(db.sql("SELECT last_error FROM runs WHERE run_id = ?").param(runId).query(String.class).single())
            .isEqualTo("HTTP 404");
    }

    @Test
    void aRefusedConnectionIsRetried() {
        int closedPort = endpoint.getAddress().getPort();
        endpoint.stop(0);                                     // nothing listens any more
        String runId = dueWebhookRun("http://127.0.0.1:" + closedPort + "/hook");
        dispatcher.dispatchDue();
        assertThat(state(runId)).isEqualTo("ready");
        assertThat(db.sql("SELECT last_error FROM runs WHERE run_id = ?").param(runId).query(String.class).single())
            .isEqualTo("ConnectException");
    }
}
