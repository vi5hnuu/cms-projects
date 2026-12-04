package com.example.kvstore.cluster;

import com.example.kvstore.model.NodeInfo;

import java.util.concurrent.CompletableFuture;
import java.util.function.Function;

/** Runs one call against another node's {@link ReplicaApi}, asynchronously. HTTP in the app, in-process in tests. */
public interface Transport {

    <T> CompletableFuture<T> call(NodeInfo to, Function<ReplicaApi, T> op);
}
