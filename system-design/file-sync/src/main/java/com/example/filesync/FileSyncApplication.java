package com.example.filesync;

import java.time.Clock;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
public class FileSyncApplication {
    public static void main(String[] args) {
        SpringApplication.run(FileSyncApplication.class, args);
    }

    /** Every time the server reads (block touches, version expiry, the collector) comes from this clock. */
    @Bean
    Clock clock() {
        return Clock.systemUTC();
    }

    @Configuration
    @EnableScheduling
    @ConditionalOnProperty(name = "filesync.scheduling", havingValue = "true")
    static class Scheduling {
    }
}
