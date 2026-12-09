package com.example.wallet;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableScheduling
public class WalletApplication {

    public static void main(String[] args) {
        SpringApplication.run(WalletApplication.class, args);
    }

    @Bean
    Clock clock() {
        return Clock.systemUTC();
    }

    @Bean(destroyMethod = "close")
    Partitions partitions(@Value("${wallet.partitions}") int count, @Value("${wallet.data-dir}") Path dir,
                          Clock clock) {
        return Partitions.start(count, dir, clock, Duration.ofSeconds(1));
    }

    @Bean
    TransferCoordinator coordinator(Partitions partitions) {
        return new TransferCoordinator(partitions, new Retry(3, Duration.ofMillis(50)));
    }

    @Bean
    RecoveryJob recoveryJob(Partitions partitions, TransferCoordinator coordinator, Clock clock) {
        return new RecoveryJob(partitions, coordinator, clock);
    }
}
