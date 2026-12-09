package com.example.mq;

import java.nio.file.Path;
import java.time.Clock;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableScheduling
@EnableConfigurationProperties(BrokerProperties.class)
public class MessageQueueApplication {

    public static void main(String[] args) {
        SpringApplication.run(MessageQueueApplication.class, args);
    }

    @Bean
    Clock clock() {
        return Clock.systemUTC();
    }

    @Bean
    PartitionLog partitionLog(BrokerProperties p) {
        return PartitionLog.open(Path.of(p.dataDir()), p.segmentBytes());
    }

    @Bean
    Partition partition(BrokerProperties p, PartitionLog log, Clock clock) {
        return new Partition(p.brokerId(), p.leaderId(), p.replicas(), log,
                p.minInsyncReplicas(), p.replicaLagTimeMaxMs(), p.produceTimeoutMs(), clock);
    }

    @Bean
    ReplicaFetcher replicaFetcher(Partition partition, BrokerProperties p) {
        return new ReplicaFetcher(partition, p.brokerId(), p.leaderUrl());
    }
}
