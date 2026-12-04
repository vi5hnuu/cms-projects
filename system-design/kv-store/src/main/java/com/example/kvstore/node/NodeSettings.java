package com.example.kvstore.node;

import java.nio.file.Path;
import java.time.Duration;

/** Everything one node needs to know besides the cluster list. */
public record NodeSettings(
        String nodeId,
        Path dataDir,
        int vnodes,
        int replicas,
        Duration writeTimeout,
        Duration readTimeout,
        Duration rpcTimeout,
        long gossipIntervalMillis,
        double phiThreshold,
        int merkleDepth,
        String vvKeyPattern,
        Duration tombstoneGrace,
        boolean syncEveryWrite,
        long randomSeed) {

    /** Defaults used by the tests: N = 3, 16 vnodes per node, Cassandra's phi threshold of 8. */
    public static NodeSettings defaults(String nodeId, Path dataDir) {
        return new NodeSettings(nodeId, dataDir, 16, 3, Duration.ofMillis(300), Duration.ofMillis(300),
                Duration.ofMillis(300), 1000, 8.0, 6, ".*:desired$", Duration.ofHours(1), false,
                nodeId.hashCode());
    }
}
