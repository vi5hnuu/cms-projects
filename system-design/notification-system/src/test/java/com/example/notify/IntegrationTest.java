package com.example.notify;

import static org.awaitility.Awaitility.await;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Base for every integration test: identical annotations, so Spring builds ONE context with one PostgreSQL
 * and one Kafka. Each test makes its own users, so tests don't see each other's deliveries.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(Containers.class)
@ActiveProfiles("test")
abstract class IntegrationTest {
    private static final AtomicInteger USERS = new AtomicInteger();
    private static final HttpClient HTTP = HttpClient.newHttpClient();

    @LocalServerPort int port;
    @Autowired JdbcClient db;
    @Autowired TestClock clock;
    @Autowired Providers providers;
    @Autowired JsonMapper json;

    record Row(long id, String channel, String address, String state, String reason, int attempts,
               java.sql.Timestamp notBefore) {}

    // ---- fixtures ----

    String user(String timeZone, String quietStart, String quietEnd) {
        String id = "u-" + USERS.incrementAndGet() + "-" + UUID.randomUUID().toString().substring(0, 6);
        db.sql("INSERT INTO users VALUES (?, 'en', ?, CAST(? AS time), CAST(? AS time))")
                .params(id, timeZone, quietStart, quietEnd).update();
        return id;
    }

    String user() {
        return user("UTC", null, null);
    }

    void contact(String user, String channel, String address) {
        db.sql("INSERT INTO contacts (user_id, channel, address) VALUES (?, ?, ?)").params(user, channel, address).update();
    }

    void optIn(String user, String category, String channel) {
        db.sql("INSERT INTO preferences VALUES (?, ?, ?, true, 'app', now())").params(user, category, channel).update();
    }

    // ---- HTTP ----

    HttpResponse<String> http(String method, String path, String body, String... headers) {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
        if (body != null) b.header("Content-Type", "application/json");
        if (headers.length > 0) b.headers(headers);
        try {
            return HTTP.send(b.build(), HttpResponse.BodyHandlers.ofString());
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    HttpResponse<String> post(String key, String body) {
        return http("POST", "/v1/notifications", body, "X-Caller", "tests", "Idempotency-Key", key);
    }

    /** Sends a request with a fresh idempotency key and returns the notification ID. */
    long send(String type, String user, String data) {
        HttpResponse<String> r = post(UUID.randomUUID().toString(),
                "{\"type\":\"" + type + "\",\"user_id\":\"" + user + "\",\"data\":" + data + "}");
        if (r.statusCode() != 202) throw new AssertionError(r.statusCode() + " " + r.body());
        return json.readTree(r.body()).get("id").asLong();
    }

    JsonNode body(HttpResponse<String> r) {
        return json.readTree(r.body());
    }

    // ---- reading results ----

    List<Row> deliveries(long notificationId) {
        return db.sql("""
                SELECT d.id, d.channel, c.address, d.state, d.reason, d.attempts, d.not_before
                FROM deliveries d JOIN contacts c USING (contact_id) WHERE notification_id = ? ORDER BY d.id""")
                .param(notificationId).query(Row.class).list();
    }

    /** Waits until the notification has exactly one delivery in this state, and returns it. */
    Row awaitOne(long notificationId, String state) {
        await().atMost(Duration.ofSeconds(45)).pollInterval(Duration.ofMillis(100)).until(() -> {
            List<Row> rows = deliveries(notificationId);
            return rows.size() == 1 && rows.get(0).state().equals(state);
        });
        return deliveries(notificationId).get(0);
    }

    List<FakeProvider.Accepted> accepted(String provider, String address) {
        return ((FakeProvider) providers.get(provider)).acceptedFor(address);
    }
}
