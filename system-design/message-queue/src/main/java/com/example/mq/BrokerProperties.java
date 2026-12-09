package com.example.mq;

import java.util.List;

import org.springframework.boot.context.properties.ConfigurationProperties;

/** This broker's place in the (statically configured) replica set of the one partition it hosts. */
@ConfigurationProperties("mq")
public record BrokerProperties(
        int brokerId,
        int leaderId,
        List<Integer> replicas,
        String leaderUrl,               // followers fetch from here
        String dataDir,
        int segmentBytes,
        int minInsyncReplicas,
        long replicaLagTimeMaxMs,
        long produceTimeoutMs) {
}
