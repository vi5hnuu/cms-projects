package com.example.notify;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.http.HttpResponse;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

/** The accept step (articles 292 and 293): 202, the idempotency key, and validation before anything is stored. */
class AcceptIT extends IntegrationTest {

    @Test
    void retryWithTheSameKeyGetsTheSameIdAndOneMessage() {
        String u = user();
        contact(u, "sms", "+1555" + u);
        String key = "login/" + u;
        String body = "{\"type\":\"security.sign_in_code\",\"user_id\":\"" + u + "\",\"data\":{\"code\":\"482913\"}}";

        HttpResponse<String> first = post(key, body);
        HttpResponse<String> retry = post(key, body);

        assertThat(first.statusCode()).isEqualTo(202);
        assertThat(retry.statusCode()).isEqualTo(202);
        long id = body(first).get("id").asLong();
        assertThat(body(retry).get("id").asLong()).isEqualTo(id);
        assertThat(first.headers().firstValue("Location")).hasValue("/v1/notifications/" + id);
        assertThat(db.sql("SELECT count(*) FROM notifications WHERE idempotency_key = ?").param(key)
                .query(Long.class).single()).isEqualTo(1);
        awaitOne(id, "sent");
        assertThat(accepted("sms", "+1555" + u)).singleElement()
                .extracting(FakeProvider.Accepted::text).isEqualTo("Your Larkspur code is 482913. It expires in 10 minutes.");
    }

    @Test
    void concurrentRetriesCreateOneNotification() throws Exception {
        String u = user();
        String key = "race/" + u;
        String body = "{\"type\":\"order.delivered\",\"user_id\":\"" + u + "\",\"data\":{\"order_id\":\"L-1\"}}";
        List<Callable<Long>> calls = IntStream.range(0, 10)
                .<Callable<Long>>mapToObj(i -> () -> body(post(key, body)).get("id").asLong()).toList();
        try (var pool = Executors.newFixedThreadPool(10)) {
            List<Long> ids = pool.invokeAll(calls).stream().map(f -> {
                try { return f.get(); } catch (Exception e) { throw new IllegalStateException(e); }
            }).toList();
            assertThat(ids).hasSize(10).containsOnly(ids.get(0));
        }
        assertThat(db.sql("SELECT count(*) FROM notifications WHERE idempotency_key = ?").param(key)
                .query(Long.class).single()).isEqualTo(1);
    }

    @Test
    void badRequestsAreRejectedWithProblemDetailsAndNothingIsStored() {
        String u = user();
        String noKey = http("POST", "/v1/notifications",
                "{\"type\":\"order.delivered\",\"user_id\":\"" + u + "\",\"data\":{\"order_id\":\"L-1\"}}",
                "X-Caller", "tests").statusCode() + "";
        HttpResponse<String> unknownType = post(UUID.randomUUID().toString(),
                "{\"type\":\"order.teleported\",\"user_id\":\"" + u + "\",\"data\":{}}");
        HttpResponse<String> missingVariable = post(UUID.randomUUID().toString(),
                "{\"type\":\"order.courier_near\",\"user_id\":\"" + u + "\",\"data\":{\"courier\":\"Sam\"}}");
        HttpResponse<String> unknownUser = post(UUID.randomUUID().toString(),
                "{\"type\":\"order.delivered\",\"user_id\":\"nobody\",\"data\":{\"order_id\":\"L-1\"}}");

        assertThat(noKey).isEqualTo("400");
        assertThat(unknownType.statusCode()).isEqualTo(400);
        assertThat(unknownType.headers().firstValue("Content-Type")).hasValue("application/problem+json");
        assertThat(body(unknownType).get("detail").asString()).isEqualTo("unknown type order.teleported");
        assertThat(missingVariable.statusCode()).isEqualTo(400);
        assertThat(body(missingVariable).get("detail").asString()).isEqualTo("type order.courier_near needs data.eta_minutes");
        assertThat(unknownUser.statusCode()).isEqualTo(400);
        assertThat(db.sql("SELECT count(*) FROM notifications WHERE user_id = ?").param(u)
                .query(Long.class).single()).isZero();
    }
}
