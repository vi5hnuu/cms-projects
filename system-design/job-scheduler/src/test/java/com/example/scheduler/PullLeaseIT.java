package com.example.scheduler;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.web.server.LocalServerPort;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Article 360, deep dive 2, through the HTTP API: leases, heartbeats, expiry, and a stale token refused with 409. */
class PullLeaseIT extends IntegrationTest {
    @LocalServerPort int port;
    final HttpClient http = HttpClient.newHttpClient();
    final JsonMapper json = JsonMapper.builder().build();

    HttpResponse<String> post(String path, String body) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
            .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(body)).build(),
            HttpResponse.BodyHandlers.ofString());
    }

    JsonNode lease(String worker, int maxRuns) throws Exception {
        HttpResponse<String> r = post("/v1/queues/exports/runs:lease",
            "{\"worker\":\"" + worker + "\",\"max_runs\":" + maxRuns + "}");
        assertThat(r.statusCode()).isEqualTo(200);
        return json.readTree(r.body());
    }

    int call(String runId, String action, long token) throws Exception {
        return post("/v1/runs/" + runId + ":" + action, "{\"lease_token\":" + token + "}").statusCode();
    }

    /** Creates a one-time schedule through the API, due a few seconds ago, and fires it. */
    String dueRun(String payload) throws Exception {
        String at = Instant.now().minusSeconds(5).toString();
        HttpResponse<String> created = post("/v1/schedules", """
            {"schedule": {"at": "%s"}, "target": {"queue": "exports"}, "payload": %s}""".formatted(at, payload));
        assertThat(created.statusCode()).isEqualTo(201);
        return fireAllShards().getFirst();
    }

    void leaseRunsOut(String runId) {   // the holder froze past its lease, by the database's clock
        db.sql("UPDATE runs SET lease_expires_at = now() - interval '1 second' WHERE run_id = ?").param(runId).update();
    }

    @Test
    void aFrozenWorkersRunIsReleasedAndItsStaleTokenIsRefused() throws Exception {
        String r301 = dueRun("{\"n\":301}");
        String r302 = dueRun("{\"n\":302}");
        String r303 = dueRun("{\"n\":303}");

        JsonNode w1 = lease("w1", 2);                               // w1 takes two runs, token 1 each
        assertThat(w1).hasSize(2);
        assertThat(w1.get(0).get("lease_token").asLong()).isEqualTo(1);
        assertThat(lease("w2", 2)).hasSize(1);                     // w2 gets the third
        assertThat(lease("w2", 2)).isEmpty();                      // nothing is handed out twice while leased

        String first = w1.get(0).get("run_id").asString();
        String frozen = w1.get(1).get("run_id").asString();
        assertThat(call(first, "heartbeat", 1)).isEqualTo(200);
        assertThat(call(first, "complete", 1)).isEqualTo(200);

        leaseRunsOut(frozen);                                      // w1 freezes while working on it
        JsonNode again = lease("w2", 2);
        assertThat(again).hasSize(1);
        assertThat(again.get(0).get("run_id").asString()).isEqualTo(frozen);
        assertThat(again.get(0).get("attempt").asInt()).isEqualTo(2);       // the expiry was a failed attempt
        assertThat(again.get(0).get("lease_token").asLong()).isEqualTo(2);
        assertThat(call(frozen, "complete", 2)).isEqualTo(200);

        assertThat(call(frozen, "heartbeat", 1)).isEqualTo(409);   // w1 wakes up: superseded
        assertThat(call(frozen, "complete", 1)).isEqualTo(409);
        assertThat(state(frozen)).isEqualTo("succeeded");
        assertThat(List.of(r301, r302, r303)).contains(first, frozen);
    }

    @Test
    void aLateWorkerThatNobodyReplacedCanStillFinish() throws Exception {
        String run = dueRun("{}");
        long token = lease("w1", 1).get(0).get("lease_token").asLong();
        leaseRunsOut(run);                                         // late, but no other worker leased it
        assertThat(call(run, "heartbeat", token)).isEqualTo(200);
        assertThat(call(run, "complete", token)).isEqualTo(200);
    }

    @Test
    void aPoisonRunThatKillsEveryWorkerEndsDeadAfterSixAttempts() throws Exception {
        String run = dueRun("{}");
        for (int attempt = 1; attempt <= RetryPolicy.MAX_ATTEMPTS; attempt++) {
            JsonNode leased = lease("w" + attempt, 1);
            assertThat(leased.get(0).get("attempt").asInt()).isEqualTo(attempt);
            leaseRunsOut(run);                                     // the worker crashed
        }
        assertThat(lease("w7", 1)).isEmpty();
        assertThat(state(run)).isEqualTo("dead");
    }

    @Test
    void aFailedAttemptWaitsForItsBackoffBeforeItCanBeLeasedAgain() throws Exception {
        String run = dueRun("{}");
        long token = lease("w1", 1).get(0).get("lease_token").asLong();
        HttpResponse<String> failed = post("/v1/runs/" + run + ":fail", "{\"lease_token\":" + token + ",\"error\":\"disk full\"}");
        assertThat(json.readTree(failed.body()).get("state").asString()).isEqualTo("ready");
        Duration wait = Duration.between(dbNow(), db.sql("SELECT next_attempt_at FROM runs WHERE run_id = ?")
            .param(run).query(java.sql.Timestamp.class).single().toInstant());
        assertThat(wait).isBetween(Duration.ofSeconds(7), Duration.ofSeconds(12));   // 10 s +-20%
        assertThat(lease("w2", 1)).isEmpty();
    }

    @Test
    void createAnswersWithTheNextThreeOccurrencesAndRejectsABadCron() throws Exception {
        HttpResponse<String> ok = post("/v1/schedules", """
            {"schedule": {"cron": "30 2 * * *", "time_zone": "Europe/Berlin"}, "target": {"queue": "exports"}}""");
        assertThat(ok.statusCode()).isEqualTo(201);
        assertThat(json.readTree(ok.body()).get("next_occurrences")).hasSize(3);
        HttpResponse<String> bad = post("/v1/schedules", """
            {"schedule": {"cron": "every day"}, "target": {"queue": "exports"}}""");
        assertThat(bad.statusCode()).isEqualTo(400);
    }
}
