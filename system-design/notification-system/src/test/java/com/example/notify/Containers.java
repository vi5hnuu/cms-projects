package com.example.notify;

import java.time.Instant;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** Real PostgreSQL and Kafka for the integration tests, same versions as docker-compose.yml. */
@TestConfiguration(proxyBeanMethods = false)
public class Containers {
    @Bean
    @ServiceConnection
    PostgreSQLContainer postgres() {
        return new PostgreSQLContainer("postgres:18.7");
    }

    @Bean
    @ServiceConnection
    KafkaContainer kafka() {
        return new KafkaContainer("apache/kafka:4.4.0");
    }

    /** 20:40 UTC on 25 November 2026: 21:40 in Berlin (quiet hours), 14:40 in Chicago, as in article 292. */
    @Bean
    @Primary
    TestClock testClock() {
        return new TestClock(Instant.parse("2026-11-25T20:40:00Z"));
    }
}
