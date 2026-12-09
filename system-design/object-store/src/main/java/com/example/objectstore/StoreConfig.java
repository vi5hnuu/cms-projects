package com.example.objectstore;

import java.net.URI;
import java.time.Duration;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.util.unit.DataSize;

/**
 * Settings under {@code store.*}. The six nodes form the project's single placement group: chunk i of every
 * segment goes to node i.
 */
@ConfigurationProperties("store")
public record StoreConfig(
        List<URI> nodes,
        DataSize segmentSize,     // 8 MiB, as in the articles
        int ackMargin,            // acknowledge a segment once k + ackMargin chunks are durable
        Duration writeDeadline,   // how long a PUT waits for the slower chunk writes
        Duration nodeTimeout,     // any single request to a data node
        Duration commitDeadline,  // the metadata service refuses object IDs older than this (6 h)
        Duration sweepMinAge) {   // the orphan sweeper only judges object IDs older than this (24 h)

    public StoreConfig {
        if (nodes == null || nodes.size() != 6) {
            throw new IllegalArgumentException("store.nodes must list 6 data nodes (RS 4+2, one chunk each)");
        }
    }
}
