package com.example.notify;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.kafka.core.KafkaTemplate;

/** One request's path: planning (article 292), idempotent hops and the worker's re-checks (article 293). */
class SendPathIT extends IntegrationTest {
    @Autowired KafkaTemplate<String, String> kafka;
    @Autowired Deliveries deliveriesRepo;

    @Test
    void theRequestsOfArticle292ArePlannedAsInItsTable() {
        clock.set(Instant.parse("2026-11-25T20:40:00Z"));   // 21:40 in Berlin, inside c-7302's quiet hours
        long courier7302 = send("order.courier_near", "c-7302", "{\"courier\":\"Sam\",\"eta_minutes\":4}");
        long courier8150 = send("order.courier_near", "c-8150", "{\"courier\":\"Ivy\",\"eta_minutes\":6}");
        long offer7302 = send("offer.weekly", "c-7302", "{\"week\":48}");
        long offer8150 = send("offer.weekly", "c-8150", "{\"week\":48}");

        // Courier near ignores quiet hours; the iPad's token is invalid, so only the iPhone gets it, in German.
        Row push = awaitOne(courier7302, "sent");
        assertThat(push.address()).isEqualTo("apns:7f3a");
        assertThat(accepted("apns", "apns:7f3a")).anySatisfy(m -> {
            assertThat(m.deliveryId()).isEqualTo(push.id());
            assertThat(m.text()).isEqualTo("Sam ist gleich bei dir (noch 4 Min.)");
            assertThat(m.collapseId()).isEqualTo("n-" + courier7302);
        });
        // No push token at all: the SMS fallback, which c-8150 opted in to.
        assertThat(awaitOne(courier8150, "sent").address()).isEqualTo("+13125550148");
        // Offers defer during quiet hours: push is off for c-7302, email waits until 07:00 Berlin = 06:00 UTC.
        Row email = awaitOne(offer7302, "scheduled");
        assertThat(email.address()).isEqualTo("ana@example.com");
        assertThat(email.notBefore().toInstant()).isEqualTo(Instant.parse("2026-11-26T06:00:00Z"));
        // Marketing is off until opted in, and c-8150 never did: no delivery at all.
        await().during(Duration.ofSeconds(1)).atMost(Duration.ofSeconds(5)).until(() -> deliveries(offer8150).isEmpty());
    }

    @Test
    void securityIsLockedOnEvenWhenTheCustomerTurnsItOff() {
        String u = user();
        contact(u, "sms", "+1555" + u);
        assertThat(http("PUT", "/v1/users/" + u + "/preferences/security/sms", "{\"enabled\":false}").statusCode())
                .isEqualTo(204);
        assertThat(awaitOne(send("security.sign_in_code", u, "{\"code\":\"111222\"}"), "sent").address())
                .isEqualTo("+1555" + u);
    }

    @Test
    void duplicateRequestsAndDuplicateTasksSendOneMessage() {
        String u = user();
        contact(u, "push", "fcm:" + u);
        long id = send("order.courier_near", u, "{\"courier\":\"Sam\",\"eta_minutes\":3}");
        Row sent = awaitOne(id, "sent");

        // The relay published twice, the planner re-read the request, a lane task was duplicated:
        kafka.send(Topics.REQUESTS, u, String.valueOf(id));
        kafka.send(Topics.REQUESTS, u, String.valueOf(id));
        kafka.send("push.high", String.valueOf(sent.id()), String.valueOf(sent.id()));

        await().during(Duration.ofSeconds(2)).atMost(Duration.ofSeconds(5)).until(() ->
                deliveries(id).size() == 1 && accepted("fcm", "fcm:" + u).size() == 1);
        assertThat(deliveries(id).get(0).attempts()).isEqualTo(1);
    }

    @Test
    void onlyOneOfManyConcurrentClaimsWins() throws Exception {
        long deliveryId = queuedDeliveryNobodyPublished();
        List<Callable<Optional<Delivery>>> claims = IntStream.range(0, 8)
                .<Callable<Optional<Delivery>>>mapToObj(i -> () -> deliveriesRepo.claim(deliveryId)).toList();
        try (var pool = Executors.newFixedThreadPool(8)) {
            long winners = pool.invokeAll(claims).stream().filter(f -> {
                try { return f.get().isPresent(); } catch (Exception e) { throw new IllegalStateException(e); }
            }).count();
            assertThat(winners).isEqualTo(1);
        }
    }

    @Test
    void anOptOutWinsOverADeliveryAlreadyPlannedAndExpiredMessagesAreNotSent() {
        clock.set(Instant.parse("2026-12-02T20:40:00Z"));   // 21:40 in Berlin
        String optsOut = user("Europe/Berlin", "21:00", "07:00");
        String stays = user("Europe/Berlin", "21:00", "07:00");
        String shortLived = user("Europe/Berlin", "21:00", "07:00");
        for (String u : List.of(optsOut, stays, shortLived)) {
            contact(u, "email", u + "@example.com");
            optIn(u, "offers", "email");
        }
        long a = send("offer.weekly", optsOut, "{\"week\":49}");
        long b = send("offer.weekly", stays, "{\"week\":49}");
        HttpResponse<String> c = post("short/" + shortLived, "{\"type\":\"offer.weekly\",\"user_id\":\"" + shortLived
                + "\",\"data\":{\"week\":49},\"expires_at\":\"2026-12-02T23:00:00Z\"}");
        long cId = body(c).get("id").asLong();
        for (long id : List.of(a, b, cId)) {
            assertThat(awaitOne(id, "scheduled").notBefore().toInstant()).isEqualTo(Instant.parse("2026-12-03T06:00:00Z"));
        }

        // Planned at night, unsubscribed before morning: the worker's re-check catches it.
        http("PUT", "/v1/users/" + optsOut + "/preferences/offers/email", "{\"enabled\":false}");
        clock.set(Instant.parse("2026-12-03T06:00:01Z"));

        assertThat(awaitOne(a, "suppressed").reason()).isEqualTo("opted_out");
        awaitOne(b, "sent");
        assertThat(awaitOne(cId, "expired").reason()).isEqualTo("expired_before_send");
        assertThat(accepted("email", optsOut + "@example.com")).isEmpty();
        assertThat(accepted("email", stays + "@example.com")).hasSize(1);
        assertThat(accepted("email", shortLived + "@example.com")).isEmpty();
    }

    /** A delivery row in 'queued' whose task was never published (as if the planner crashed right after commit). */
    private long queuedDeliveryNobodyPublished() {
        String u = user();
        contact(u, "email", u + "@example.com");
        long n = db.sql("""
                INSERT INTO notifications (caller, idempotency_key, type, user_id, data, expires_at, created_at)
                VALUES ('tests', ?, 'order.delivered', ?, '{"order_id":"L-7"}', now() + interval '1 day', now())
                RETURNING id""").params("direct/" + u, u).query(Long.class).single();   // no outbox row: never planned
        long contactId = db.sql("SELECT contact_id FROM contacts WHERE user_id = ?").param(u).query(Long.class).single();
        return db.sql("""
                INSERT INTO deliveries (notification_id, contact_id, channel, provider, lane, category, state,
                                        not_before, expires_at, queued_at)
                VALUES (?, ?, 'email', 'email', 'email.normal', 'order_updates', 'queued', ?, ?, ?) RETURNING id""")
                .params(n, contactId, Notifications.ts(clock.instant()), Notifications.ts(clock.instant().plusSeconds(3600)),
                        Notifications.ts(clock.instant()))
                .query(Long.class).single();
    }
}
