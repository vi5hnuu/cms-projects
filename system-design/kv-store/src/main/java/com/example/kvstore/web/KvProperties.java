package com.example.kvstore.web;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;

/** Node configuration (application.yml; overridden per container by KV_* environment variables). */
@ConfigurationProperties(prefix = "kv")
public record KvProperties(
        String nodeId,
        List<String> cluster,
        Path dataDir,
        int vnodes,
        int replicas,
        int defaultW,
        int defaultR,
        Duration writeTimeout,
        Duration readTimeout,
        Duration rpcTimeout,
        long gossipIntervalMs,
        double phiThreshold,
        int merkleDepth,
        String vvKeyPattern,
        Duration tombstoneGrace,
        boolean syncEveryWrite) {
}
