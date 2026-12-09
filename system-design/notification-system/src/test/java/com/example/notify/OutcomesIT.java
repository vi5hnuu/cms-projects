package com.example.notify;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.common.TopicPartition;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.kafka.core.ConsumerFactory;

/**
 * Each provider answer and where it leads (article 294, deep dive 6). The fake provider misbehaves
 * according to the address: flaky, gone, stop, bad, timeout, lost.
 */
class OutcomesIT extends IntegrationTest {
    @Autowired ConsumerFactory<String, String> consumers;

    @Test
    void temporaryFailureWaitsForRetryAfterThenSends() {
        String u = user();
        contact(u, "sms", "+1555-flaky-" + u);
        long id = send("security.sign_in_code", u, "{\"code\":\"424242\"}");

        Row waiting = awaitOne(id, "retrying");
        assertThat(waiting.reason()).isEqualTo("retry_after_5s");
        assertThat(waiting.notBefore().toInstant()).isEqualTo(clock.instant().plusSeconds(5));

        clock.advance(Duration.ofSeconds(5));          // the scheduler puts it back on sms.high
        assertThat(awaitOne(id, "sent").attempts()).isEqualTo(2);
        assertThat(accepted("sms", "+1555-flaky-" + u)).hasSize(1);
    }

    @Test
    void deadAddressIsInvalidatedAndNeverChosenAgain() {
        String u = user();
        contact(u, "push", "fcm:gone-" + u);
        contact(u, "sms", "+1555" + u);
        optIn(u, "order_updates", "sms");

        long first = send("order.courier_near", u, "{\"courier\":\"Sam\",\"eta_minutes\":4}");
        Row failed = awaitOne(first, "failed");
        assertThat(failed.channel()).isEqualTo("push");
        assertThat(failed.reason()).isEqualTo("unregistered");
        assertThat(db.sql("SELECT status FROM contacts WHERE address = ?").param("fcm:gone-" + u)
                .query(String.class).single()).isEqualTo("invalid");

        // The next courier alert has no live push token: the planner uses the SMS fallback.
        long second = send("order.courier_near", u, "{\"courier\":\"Sam\",\"eta_minutes\":1}");
        assertThat(awaitOne(second, "sent").channel()).isEqualTo("sms");
    }

    @Test
    void stopAtTheProviderBecomesOurPreference() {
        String u = user();
        contact(u, "sms", "+1555-stop-" + u);
        optIn(u, "order_updates", "sms");

        long first = send("order.courier_near", u, "{\"courier\":\"Sam\",\"eta_minutes\":4}");
        assertThat(awaitOne(first, "suppressed").reason()).isEqualTo("opted_out");
        assertThat(db.sql("SELECT source FROM preferences WHERE user_id = ? AND category = 'order_updates' AND channel = 'sms' AND NOT enabled")
                .param(u).query(String.class).single()).isEqualTo("provider");

        long second = send("order.courier_near", u, "{\"courier\":\"Sam\",\"eta_minutes\":1}");
        await().during(Duration.ofSeconds(1)).atMost(Duration.ofSeconds(5)).until(() -> deliveries(second).isEmpty());
    }

    @Test
    void ourOwnBugGoesToTheDeadLetterTopicWithoutRetries() {
        String u = user();
        contact(u, "push", "fcm:bad-" + u);
        long id = send("order.courier_near", u, "{\"courier\":\"Sam\",\"eta_minutes\":4}");

        Row failed = awaitOne(id, "failed");
        assertThat(failed.reason()).isEqualTo("dead_letter: 400 bad request");
        assertThat(failed.attempts()).isEqualTo(1);

        try (Consumer<String, String> c = consumers.createConsumer("dlq-check-" + u, null)) {
            TopicPartition p = new TopicPartition("push.dlq", 0);
            c.assign(List.of(p));
            c.seekToBeginning(List.of(p));
            List<String> entries = new ArrayList<>();
            await().atMost(Duration.ofSeconds(10)).until(() -> {
                c.poll(Duration.ofMillis(200)).forEach(r -> { if (r.key().equals(String.valueOf(failed.id()))) entries.add(r.value()); });
                return !entries.isEmpty();
            });
            assertThat(entries.get(0)).contains("\"type\":\"order.courier_near\"", "\"error\":\"400 bad request\"");
        }
    }

    @Test
    void smsWithNoAnswerIsLookedUpAfterAMinuteAndNotResent() {
        String u = user();
        contact(u, "sms", "+1555-timeout-" + u);      // the provider takes it, the answer never comes
        long id = send("security.sign_in_code", u, "{\"code\":\"777000\"}");
        assertThat(awaitOne(id, "unknown").reason()).isEqualTo("no_answer");

        clock.advance(Duration.ofSeconds(30));
        await().during(Duration.ofSeconds(2)).atMost(Duration.ofSeconds(5)).until(() -> deliveries(id).get(0).state().equals("unknown"));

        clock.advance(Duration.ofSeconds(31));         // a minute after the call: now the lookup can be trusted
        Row sent = awaitOne(id, "sent");
        assertThat(sent.reason()).isEqualTo("found_by_lookup");
        assertThat(sent.attempts()).isEqualTo(1);
        assertThat(accepted("sms", "+1555-timeout-" + u)).hasSize(1);
    }

    @Test
    void securityTextTheProviderNeverGotIsResent() {
        String u = user();
        contact(u, "sms", "+1555-lost-" + u);
        long id = send("security.sign_in_code", u, "{\"code\":\"123456\"}");
        awaitOne(id, "unknown");

        clock.advance(Duration.ofSeconds(61));
        Row sent = awaitOne(id, "sent");
        assertThat(sent.reason()).isEqualTo("not_found_resent");
        assertThat(sent.attempts()).isEqualTo(2);
        assertThat(accepted("sms", "+1555-lost-" + u)).hasSize(1);
    }

    @Test
    void offerInDoubtIsNeverResent() {
        String u = user();
        contact(u, "email", "lost-" + u + "@example.com");
        optIn(u, "offers", "email");
        long id = send("offer.weekly", u, "{\"week\":50}");
        awaitOne(id, "unknown");

        clock.advance(Duration.ofSeconds(61));
        assertThat(awaitOne(id, "failed").reason()).isEqualTo("unknown_outcome");
        assertThat(accepted("email", "lost-" + u + "@example.com")).isEmpty();
    }

    @Test
    void pushInDoubtIsResentWithTheSameCollapseId() {
        String u = user();
        contact(u, "push", "fcm:timeout-" + u);
        long id = send("order.courier_near", u, "{\"courier\":\"Sam\",\"eta_minutes\":4}");
        awaitOne(id, "unknown");

        clock.advance(Duration.ofSeconds(61));
        assertThat(awaitOne(id, "sent").reason()).isEqualTo("resent_same_collapse_id");
        // The provider got it twice; the device merges copies with one collapse ID into one notification.
        assertThat(accepted("fcm", "fcm:timeout-" + u)).hasSize(2)
                .extracting(FakeProvider.Accepted::collapseId).containsOnly("n-" + id);
    }

    @Test
    void aWorkerThatDiedMidSendIsFoundByTheSweeper() {
        String u = user();
        contact(u, "sms", "+1555" + u);
        long contactId = db.sql("SELECT contact_id FROM contacts WHERE user_id = ?").param(u).query(Long.class).single();
        long n = db.sql("""
                INSERT INTO notifications (caller, idempotency_key, type, user_id, data, expires_at, created_at)
                VALUES ('tests', ?, 'security.sign_in_code', ?, '{"code":"999111"}', ?, ?) RETURNING id""")
                .params("crash/" + u, u, Notifications.ts(clock.instant().plusSeconds(600)), Notifications.ts(clock.instant()))
                .query(Long.class).single();
        // Claimed three minutes ago, then the process died: no result was ever recorded.
        Instant claimed = clock.instant().minus(Duration.ofMinutes(3));
        db.sql("""
                INSERT INTO deliveries (notification_id, contact_id, channel, provider, lane, category, state, attempts,
                                        not_before, expires_at, claimed_at)
                VALUES (?, ?, 'sms', 'sms', 'sms.high', 'security', 'sending', 1, ?, ?, ?)""")
                .params(n, contactId, Notifications.ts(claimed), Notifications.ts(clock.instant().plusSeconds(600)),
                        Notifications.ts(claimed))
                .update();

        Row sent = awaitOne(n, "sent");                 // sending -> unknown -> lookup finds nothing -> resent
        assertThat(sent.reason()).isEqualTo("not_found_resent");
        assertThat(sent.attempts()).isEqualTo(2);
        assertThat(accepted("sms", "+1555" + u)).hasSize(1);
    }
}
