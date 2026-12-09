package com.example.scheduler;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * Base of every *IT: one Spring context and one real PostgreSQL (same version as docker-compose.yml) for all of them.
 * The background loops are off; tests call the fire step and the dispatcher themselves, and "move time" by editing
 * timestamps in rows, because every due/expiry decision uses the database's clock.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(IntegrationTest.Postgres.class)
@ActiveProfiles("test")
abstract class IntegrationTest {

    @TestConfiguration(proxyBeanMethods = false)
    static class Postgres {
        @Bean
        @ServiceConnection
        PostgreSQLContainer postgres() {
            return new PostgreSQLContainer("postgres:18.7");
        }
    }

    @Autowired JdbcClient db;
    @Autowired Schedules schedules;
    @Autowired ShardLeases leases;
    @Autowired FireStep fireStep;

    @BeforeEach
    void cleanDatabase() {
        db.sql("TRUNCATE runs, schedules").update();
        db.sql("UPDATE shard_leases SET owner = NULL, expires_at = '-infinity'").update();
    }

    Instant dbNow() {
        return db.sql("SELECT now()").query(java.sql.Timestamp.class).single().toInstant();
    }

    int shardOf(long scheduleId) {
        return db.sql("SELECT shard FROM schedules WHERE id = ?").param(scheduleId).query(Integer.class).single();
    }

    /** One timer pass over every shard, as a node holding all eight leases would do it. */
    List<String> fireAllShards() {
        List<String> fired = new ArrayList<>();
        for (int shard = 0; shard < Schedules.SHARDS; shard++) {
            long token = leases.tryAcquire(shard, "test-timer").orElseGet(() -> 0);
            if (token == 0) {
                token = db.sql("SELECT token FROM shard_leases WHERE shard = ?").param(shard).query(Long.class).single();
            }
            fired.addAll(fireStep.fire(shard, token));
        }
        return fired;
    }

    String state(String runId) {
        return db.sql("SELECT state FROM runs WHERE run_id = ?").param(runId).query(String.class).single();
    }
}
