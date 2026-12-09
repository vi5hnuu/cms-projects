package com.example.notify;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Publishes outbox rows to the request log, at least once: a crash after publishing and before the
 * DELETE commits publishes them again, and planning is idempotent (article 293, deep dive 1).
 */
@Component
public class OutboxRelay {
    private static final Logger log = LoggerFactory.getLogger(OutboxRelay.class);
    private final JdbcClient db;
    private final KafkaTemplate<String, String> kafka;
    private final TransactionTemplate tx;

    OutboxRelay(JdbcClient db, KafkaTemplate<String, String> kafka, TransactionTemplate tx) {
        this.db = db;
        this.kafka = kafka;
        this.tx = tx;
    }

    record Row(long id, String topic, String key, String payload) {}

    @Scheduled(fixedDelay = 200)
    void relay() {
        try {
            tx.executeWithoutResult(s -> {
                List<Row> rows = db.sql("SELECT id, topic, key, payload FROM outbox ORDER BY id LIMIT 100 FOR UPDATE SKIP LOCKED")
                        .query(Row.class).list();
                if (rows.isEmpty()) return;
                CompletableFuture<?>[] sends = rows.stream()
                        .map(r -> kafka.send(r.topic(), r.key(), r.payload())).toArray(CompletableFuture[]::new);
                try {
                    CompletableFuture.allOf(sends).get(10, TimeUnit.SECONDS);   // acknowledged by Kafka
                } catch (Exception e) {
                    throw new IllegalStateException("publish failed", e);      // rows stay; next pass retries
                }
                db.sql("DELETE FROM outbox WHERE id = ANY (?)")
                        .param(rows.stream().mapToLong(Row::id).boxed().toArray(Long[]::new)).update();
            });
        } catch (RuntimeException e) {
            // send() itself can throw when the broker is unreachable (max.block.ms), not only fail the future.
            log.warn("Kafka unreachable, accepted requests wait in the outbox: {}", e.getMessage());
        }
    }
}
