package com.example.objectstore;

import java.io.IOException;
import java.time.Clock;
import java.time.Instant;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Deletes bytes no key points at: PUTs that crashed or failed before their commit, overwritten and deleted
 * objects. Safe because of the commit deadline: any commit of an ID happens before bornAt + commitDeadline,
 * long before the sweeper judges that ID (bornAt + sweepMinAge), so "not referenced" means "never will be".
 */
@Component
public class OrphanSweeper {
    private static final Logger log = LoggerFactory.getLogger(OrphanSweeper.class);

    private final MetadataService metadata;
    private final DataNodes nodes;
    private final Clock clock;
    private final StoreConfig config;

    public OrphanSweeper(MetadataService metadata, DataNodes nodes, Clock clock, StoreConfig config) {
        this.metadata = metadata;
        this.nodes = nodes;
        this.clock = clock;
        this.config = config;
    }

    @Scheduled(fixedDelayString = "${store.sweep-interval}")
    public void sweepAll() {
        for (DataNodeClient node : nodes.all()) {
            try {
                int deleted = sweep(node);
                if (deleted > 0) log.info("swept {} orphaned object IDs from {}", deleted, node.id());
            } catch (IOException e) {
                log.warn("skipping {} this round: {}", node.id(), e.getMessage());   // down nodes are swept later
            }
        }
    }

    /** Returns how many object IDs it deleted from this node. */
    public int sweep(DataNodeClient node) throws IOException {
        // Compute the cutoff first, then take the metadata snapshot.
        Instant cutoff = clock.instant().minus(config.sweepMinAge());          // 24 h, far beyond the deadline
        Set<ObjectId> live = metadata.referencedObjectIds();                   // every key's object ID, one snapshot
        int deleted = 0;
        for (ObjectId id : node.objectIdsBornBefore(cutoff)) {
            if (!live.contains(id)) {                                          // never referenced, never will be
                node.delete(id);
                deleted++;
            }
        }
        return deleted;
    }
}
