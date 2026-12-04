package com.example.crawler;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.test.context.DynamicPropertyRegistrar;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** Real PostgreSQL (same version as docker-compose.yml) and the synthetic web, plus the test clock. */
@TestConfiguration(proxyBeanMethods = false)
public class Containers {
    @Bean
    @ServiceConnection
    PostgreSQLContainer postgres() {
        return new PostgreSQLContainer("postgres:18.7");
    }

    @Bean
    GenericContainer<?> syntheticWeb() {
        return SyntheticWeb.container();
    }

    /** Every request of the crawler goes to the synthetic web, which serves all the fake hosts. */
    @Bean
    DynamicPropertyRegistrar crawlerProxy(GenericContainer<?> syntheticWeb) {
        return registry -> registry.add("crawler.http-proxy", () -> SyntheticWeb.proxy(syntheticWeb));
    }

    @Bean
    @Primary
    TestClock testClock() {
        return new TestClock();
    }
}
