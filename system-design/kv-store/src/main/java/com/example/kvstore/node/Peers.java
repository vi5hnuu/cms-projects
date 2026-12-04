package com.example.kvstore.node;

import com.example.kvstore.cluster.ReplicaApi;
import com.example.kvstore.cluster.Transport;
import com.example.kvstore.model.NodeInfo;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.function.Function;

/** Calls a node: this node's own replica directly, any other node through the transport. */
public final class Peers {

    private final NodeInfo self;
    private final Transport transport;
    private final ExecutorService executor;
    private ReplicaApi local;

    public Peers(NodeInfo self, Transport transport, ExecutorService executor) {
        this.self = self;
        this.transport = transport;
        this.executor = executor;
    }

    void bindLocal(ReplicaApi local) {
        this.local = local;
    }

    public <T> CompletableFuture<T> call(NodeInfo node, Function<ReplicaApi, T> op) {
        if (node.equals(self)) {
            return CompletableFuture.supplyAsync(() -> op.apply(local), executor);
        }
        return transport.call(node, op);
    }
}
