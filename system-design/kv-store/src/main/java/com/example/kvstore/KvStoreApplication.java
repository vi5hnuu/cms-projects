package com.example.kvstore;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@ConfigurationPropertiesScan
@EnableScheduling
public class KvStoreApplication {

    public static void main(String[] args) {
        // Cache DNS answers for 5 s only: a restarted container can come back with a different IP address.
        java.security.Security.setProperty("networkaddress.cache.ttl", "5");
        SpringApplication.run(KvStoreApplication.class, args);
    }
}
