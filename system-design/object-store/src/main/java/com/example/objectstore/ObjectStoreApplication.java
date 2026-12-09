package com.example.objectstore;

import java.io.IOException;
import java.nio.file.Path;
import java.security.Security;
import java.time.Clock;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.context.annotation.Bean;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * One image, two roles. By default this is the API front end (Spring Boot, metadata in PostgreSQL).
 * With ROLE=datanode it is a data node: a tiny chunk server without Spring, so six of them stay cheap.
 */
@SpringBootApplication
@ConfigurationPropertiesScan
@EnableScheduling
public class ObjectStoreApplication {

    public static void main(String[] args) throws IOException {
        if ("datanode".equals(System.getenv("ROLE"))) {
            int port = Integer.parseInt(System.getenv().getOrDefault("PORT", "9000"));
            DataNode.start(port, Path.of(System.getenv().getOrDefault("DATA_DIR", "/data")));
            return;
        }
        // Look data nodes up by name on every new connection. Docker gives a restarted container a new IP and
        // may hand its old one to another node: with the JVM's default 30 s DNS cache, chunk 4 meant for dn-c1
        // once landed on dn-a1, two chunks in one failure domain. The failed lookups of a stopped node are cached
        // too (10 s), which kept a restarted node unreachable.
        Security.setProperty("networkaddress.cache.ttl", "0");
        Security.setProperty("networkaddress.cache.negative.ttl", "0");
        SpringApplication.run(ObjectStoreApplication.class, args);
    }

    @Bean
    Clock clock() {
        return Clock.systemUTC();
    }

    @Bean
    ReedSolomon codec() {
        return new ReedSolomon(4, 2);   // 4 data + 2 parity chunks per segment, one chunk per data node
    }
}
