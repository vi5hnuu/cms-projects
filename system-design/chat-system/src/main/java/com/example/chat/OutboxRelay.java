package com.example.chat;

import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/**
 * Drains the outbox into the fan-out worker, oldest first. Production reads the outbox with change data
 * capture into Kafka (article 299); polling every 50 ms keeps the project to PostgreSQL and Redis.
 * Delivery is at least once: a crash after the worker ran but before the delete replays the event, which
 * the worker tolerates (member state is replay-safe, devices drop a seq they already have).
 */
@Component
public class OutboxRelay {
    private static final long RELAY_LOCK = 299;   // one relay at a time across all instances, so events go in order

    private final JdbcClient db;
    private final TransactionTemplate tx;
    private final JsonMapper json;
    private final FanOutWorker worker;

    OutboxRelay(JdbcClient db, TransactionTemplate tx, JsonMapper json, FanOutWorker worker) {
        this.db = db;
        this.tx = tx;
        this.json = json;
        this.worker = worker;
    }

    @Scheduled(fixedDelay = 50)
    public void relay() {
        tx.executeWithoutResult(status -> {
            boolean mine = db.sql("SELECT pg_try_advisory_xact_lock(?)").param(RELAY_LOCK).query(Boolean.class).single();
            if (!mine) return;
            List<Row> rows = db.sql("SELECT id, payload FROM outbox ORDER BY id LIMIT 100").query(Row.class).list();
            for (Row row : rows) {
                worker.onMessageStored(json.readValue(row.payload(), MessageStored.class));
                db.sql("DELETE FROM outbox WHERE id = ?").param(row.id()).update();
            }
        });
    }

    record Row(long id, String payload) {
    }
}
