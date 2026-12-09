package com.example.mq;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/**
 * Three real brokers in one JVM, replicating over HTTP: broker 1 leads, 2 and 3 fetch from it.
 * replica.lag.time.max.ms is 1 s here so the ISR changes within the test.
 */
class ClusterIT {
    static final HttpClient HTTP = HttpClient.newHttpClient();
    static final JsonMapper JSON = JsonMapper.builder().build();

    @TempDir Path dir;
    ConfigurableApplicationContext b1, b2, b3;
    int leaderPort;

    ConfigurableApplicationContext broker(int id) {
        ConfigurableApplicationContext ctx = new SpringApplicationBuilder(MessageQueueApplication.class).run(   // args beat application.properties
                "--server.port=0",
                "--mq.broker-id=" + id,
                "--mq.leader-url=http://localhost:" + leaderPort,
                "--mq.data-dir=" + dir.resolve("broker" + id),
                "--mq.replica-lag-time-max-ms=1000",
                "--mq.produce-timeout-ms=10000");
        if (id == 1) leaderPort = port(ctx);
        return ctx;
    }

    static int port(ConfigurableApplicationContext ctx) {
        return Integer.parseInt(ctx.getEnvironment().getProperty("local.server.port"));
    }

    @AfterEach
    void stop() {
        for (var ctx : new ConfigurableApplicationContext[] {b3, b2, b1}) if (ctx != null) ctx.close();
    }

    static HttpResponse<String> get(ConfigurableApplicationContext ctx, String path) throws Exception {
        return HTTP.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port(ctx) + path)).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    static JsonNode json(ConfigurableApplicationContext ctx, String path) throws Exception {
        return JSON.readTree(get(ctx, path).body());
    }

    static HttpResponse<String> produce(ConfigurableApplicationContext ctx, int seq, String... records) throws Exception {
        String body = "{\"producerId\":4711,\"producerEpoch\":0,\"baseSequence\":" + seq + ",\"records\":"
                + JSON.writeValueAsString(records) + "}";
        return HTTP.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port(ctx) + "/produce"))
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(body)).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    static String isr(ConfigurableApplicationContext leader) throws Exception {
        return json(leader, "/partition").get("isr").toString();
    }

    @Test
    void replicatesCommitsAndRefusesWritesBelowMinIsr() throws Exception {
        b1 = broker(1);
        b2 = broker(2);
        b3 = broker(3);

        // acks=all: answered once both followers' next fetches have moved the high watermark past the batch.
        HttpResponse<String> r = produce(b1, 0, "a", "b", "c");
        assertThat(r.statusCode()).isEqualTo(200);
        assertThat(r.body()).isEqualTo("{\"baseOffset\":0}");
        for (var f : new ConfigurableApplicationContext[] {b2, b3})       // followers learn the HW a fetch later
            await().atMost(Duration.ofSeconds(5)).until(() -> json(f, "/partition").get("highWatermark").asLong() == 3);
        assertThat(json(b2, "/partition").get("logEndOffset").asLong()).isEqualTo(3);

        // A consumer asking for offset 1 gets the whole batch from the broker; the earlier record is skipped.
        assertThat(get(b1, "/records?offset=1").body())
                .isEqualTo("{\"highWatermark\":3,\"records\":[{\"offset\":1,\"value\":\"b\"},{\"offset\":2,\"value\":\"c\"}]}");

        // The producer retries after a lost acknowledgement: same answer, nothing stored twice.
        assertThat(produce(b1, 0, "a", "b", "c").body()).isEqualTo("{\"baseOffset\":0}");
        assertThat(json(b1, "/partition").get("logEndOffset").asLong()).isEqualTo(3);

        // Long poll: a consumer waiting at the end gets the next records as soon as they commit.
        CompletableFuture<HttpResponse<String>> poll = CompletableFuture.supplyAsync(() -> {
            try { return get(b1, "/records?offset=3&maxWaitMs=10000"); } catch (Exception e) { throw new RuntimeException(e); }
        });
        assertThat(produce(b1, 3, "d").statusCode()).isEqualTo(200);
        assertThat(poll.get().body()).contains("{\"offset\":3,\"value\":\"d\"}");

        // Broker 3 dies: it leaves the ISR after the lag time, and writes go on with two copies.
        b3.close();
        b3 = null;
        await().atMost(Duration.ofSeconds(10)).until(() -> isr(b1).equals("[1,2]"));
        assertThat(produce(b1, 4, "e").statusCode()).isEqualTo(200);

        // Broker 2 dies too: one copy left, below min.insync.replicas = 2. acks=all writes are refused.
        b2.close();
        b2 = null;
        await().atMost(Duration.ofSeconds(10)).until(() -> isr(b1).equals("[1]"));
        r = produce(b1, 5, "f");
        assertThat(r.statusCode()).isEqualTo(503);
        assertThat(r.body()).contains("NOT_ENOUGH_REPLICAS");

        // Broker 2 restarts from its data directory, catches up and rejoins; the same write now succeeds.
        b2 = broker(2);
        await().atMost(Duration.ofSeconds(10)).until(() -> isr(b1).equals("[1,2]"));
        assertThat(produce(b1, 5, "f").body()).isEqualTo("{\"baseOffset\":5}");

        // Only the leader takes writes.
        assertThat(produce(b2, 6, "g").statusCode()).isEqualTo(421);
    }
}
