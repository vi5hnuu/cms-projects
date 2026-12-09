package com.example.notify;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.kafka.config.KafkaListenerEndpointRegistry;
import org.springframework.kafka.listener.MessageListenerContainer;

/**
 * Article 293, deep dive 2: a campaign backlog in push.bulk doesn't delay a courier alert in push.high,
 * although both go through the same provider and its limiter (30 sends a second for FCM in the test profile).
 * The test checks ordering in the provider's log, not wall-clock time: when the courier alert reached the
 * provider, most of the campaign was still waiting.
 */
class LanesIT extends IntegrationTest {
    static final int CAMPAIGN = 300;   // ten seconds of FCM quota

    @Autowired KafkaListenerEndpointRegistry registry;

    @Test
    void highLaneIsNotStuckBehindABulkBacklog() {
        // Hold the bulk consumer until the whole campaign is queued, however slowly this machine creates it.
        MessageListenerContainer bulk = registry.getListenerContainer("workers-push.bulk");
        bulk.pause();
        await().atMost(Duration.ofSeconds(30)).until(bulk::isContainerPaused);

        List<Long> offers = new ArrayList<>();
        for (int i = 0; i < CAMPAIGN; i++) {
            String u = user();
            contact(u, "push", "fcm:bulk-" + u);
            optIn(u, "offers", "push");
            offers.add(send("offer.weekly", u, "{\"week\":51}"));
        }
        await().atMost(Duration.ofSeconds(60)).until(() -> countAmong(offers, "queued") == CAMPAIGN);
        bulk.resume();
        await().atMost(Duration.ofSeconds(30)).until(() -> countAmong(offers, "sent") >= 5);    // the campaign is going out

        String waiting = user();
        contact(waiting, "push", "fcm:" + waiting);
        long courier = send("order.courier_near", waiting, "{\"courier\":\"Sam\",\"eta_minutes\":4}");
        awaitOne(courier, "sent");

        // Offers the provider accepted before the courier alert. In one shared queue it would be nearly all 300.
        List<FakeProvider.Accepted> log = ((FakeProvider) providers.get("fcm")).accepted();
        int courierAt = 0;
        while (!log.get(courierAt).address().equals("fcm:" + waiting)) courierAt++;
        long offersBefore = log.subList(0, courierAt).stream().filter(m -> m.address().startsWith("fcm:bulk-")).count();
        assertThat(CAMPAIGN - offersBefore).isGreaterThan(150);   // still queued when the courier alert went out

        // Stop the rest of the campaign so later tests get the provider's full rate back.
        db.sql("UPDATE deliveries SET state = 'suppressed', reason = 'test_cleanup' WHERE lane = 'push.bulk' AND state = 'queued'")
                .update();
    }

    private long countAmong(List<Long> ids, String state) {
        return db.sql("SELECT count(*) FROM deliveries WHERE state = ? AND notification_id = ANY (?)")
                .params(state, ids.toArray(Long[]::new)).query(Long.class).single();
    }
}
