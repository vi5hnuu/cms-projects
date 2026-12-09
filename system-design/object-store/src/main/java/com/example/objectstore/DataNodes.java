package com.example.objectstore;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import org.springframework.stereotype.Component;

/**
 * The cluster map, reduced to one placement group of six nodes in three zones (two per zone):
 * chunk i of every segment lives on node i.
 */
@Component
public class DataNodes {
    private final List<DataNodeClient> nodes;

    public DataNodes(StoreConfig config) {
        nodes = config.nodes().stream().map(uri -> new DataNodeClient(uri, config.nodeTimeout())).toList();
    }

    public List<DataNodeClient> all() {
        return nodes;
    }

    /** Sends chunk i to node i, all in parallel. */
    public List<CompletableFuture<Boolean>> write(ObjectId id, int segment, byte[][] chunks) {
        List<CompletableFuture<Boolean>> writes = new ArrayList<>();
        for (int i = 0; i < chunks.length; i++) writes.add(nodes.get(i).write(chunkName(id, segment, i), chunks[i]));
        return writes;
    }

    public CompletableFuture<byte[]> read(ObjectId id, int segment, int index) {
        return nodes.get(index).read(chunkName(id, segment, index));
    }

    static String chunkName(ObjectId id, int segment, int index) {
        return id + "." + segment + "." + index;
    }
}
