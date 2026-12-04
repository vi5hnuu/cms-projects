package com.example.kvstore.node;

import com.example.kvstore.cluster.ReplicaApi;
import com.example.kvstore.cluster.Transport;
import com.example.kvstore.model.NodeInfo;

import java.net.ConnectException;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Function;

/**
 * The network between in-JVM nodes, with the two faults the tests need: a stopped node refuses connections at
 * once, while a partitioned link silently drops calls (the future never completes, so the caller times out,
 * as with a real network partition).
 */
final class InMemoryNetwork implements AutoCloseable {

    final Map<String, KvNode> nodes = new ConcurrentHashMap<>();
    private final Set<String> stopped = ConcurrentHashMap.newKeySet();
    private final Set<String> cutLinks = ConcurrentHashMap.newKeySet();
    private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();

    Transport transportFor(String from) {
        return new Transport() {
            @Override
            public <T> CompletableFuture<T> call(NodeInfo to, Function<ReplicaApi, T> op) {
                if (stopped.contains(to.id())) {
                    return CompletableFuture.failedFuture(new ConnectException("connection refused: " + to.id()));
                }
                if (cutLinks.contains(link(from, to.id()))) {
                    return new CompletableFuture<>();   // dropped: never answers
                }
                KvNode target = nodes.get(to.id());
                return CompletableFuture.supplyAsync(() -> op.apply(target.replica()), executor);
            }
        };
    }

    void stop(String id) {
        stopped.add(id);
    }

    void start(String id) {
        stopped.remove(id);
    }

    void cut(String a, String b) {
        cutLinks.add(link(a, b));
        cutLinks.add(link(b, a));
    }

    void healAll() {
        cutLinks.clear();
    }

    private static String link(String from, String to) {
        return from + ">" + to;
    }

    @Override
    public void close() {
        executor.shutdownNow();
    }
}
