package com.example.notify;

import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;

/** Our own bugs go to <channel>.dlq at once: retrying them only burns quota and hides the bug. */
@Component
public class DeadLetters {
    private static final Logger log = LoggerFactory.getLogger(DeadLetters.class);
    private final JdbcClient db;
    private final KafkaTemplate<String, String> kafka;

    DeadLetters(JdbcClient db, KafkaTemplate<String, String> kafka) {
        this.db = db;
        this.kafka = kafka;
    }

    public void publish(Delivery d, String reason) {
        String entry = "{\"delivery_id\":" + d.id() + ",\"type\":\"" + d.type() + "\",\"error\":\"" + reason + "\"}";
        try {
            kafka.send(Topics.deadLetters(d.channel()), String.valueOf(d.id()), entry).get(10, TimeUnit.SECONDS);
        } catch (Exception e) {
            throw new IllegalStateException("dead-letter publish failed", e);
        }
        db.sql("UPDATE deliveries SET state = 'failed', reason = ? WHERE id = ? AND state = 'sending'")
                .params("dead_letter: " + reason, d.id()).update();
        log.error("ALERT delivery {} ({}) dead-lettered to {}: {}", d.id(), d.type(), Topics.deadLetters(d.channel()), reason);
    }
}
