package com.example.filesync;

import java.time.Instant;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** Real PostgreSQL for the integration tests (same version as docker-compose.yml) and a settable clock. */
@TestConfiguration(proxyBeanMethods = false)
public class Containers {
    @Bean
    @ServiceConnection
    PostgreSQLContainer postgres() {
        return new PostgreSQLContainer("postgres:18.7");
    }

    @Bean
    @Primary
    TestClock testClock() {
        return new TestClock(Instant.parse("2026-12-01T12:00:00Z"));
    }
}
