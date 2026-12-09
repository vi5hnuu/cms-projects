package com.example.video;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.test.context.DynamicPropertyRegistrar;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.MountableFile;

/** Real PostgreSQL and a real S3-compatible store (SeaweedFS), the same versions and config as docker-compose.yml. */
@TestConfiguration(proxyBeanMethods = false)
public class Containers {
    @Bean
    @ServiceConnection
    PostgreSQLContainer postgres() {
        return new PostgreSQLContainer("postgres:18.7");
    }

    @Bean
    GenericContainer<?> objectStore() {
        return new GenericContainer<>("chrislusf/seaweedfs:4.57")
                .withCopyFileToContainer(MountableFile.forHostPath("storage/s3.json"), "/etc/seaweedfs/s3.json")
                .withCommand("mini", "-dir=/data", "-s3.config=/etc/seaweedfs/s3.json", "-admin.ui=false",
                        "-mq.broker=false", "-s3.port.iceberg=0", "-s3.port.lance=0")
                .withExposedPorts(8333)
                .waitingFor(Wait.forHttp("/healthz").forPort(8333));
    }

    @Bean
    DynamicPropertyRegistrar storageProperties(GenericContainer<?> objectStore) {
        return registry -> {
            String url = "http://" + objectStore.getHost() + ":" + objectStore.getMappedPort(8333);
            registry.add("storage.endpoint", () -> url);
            registry.add("storage.public-endpoint", () -> url);
        };
    }

    @Bean
    @Primary
    TestClock testClock() {
        return new TestClock(IntegrationTest.START);
    }
}
