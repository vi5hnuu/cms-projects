package com.example.kvstore.web;

import com.example.kvstore.cluster.Heartbeat;
import com.example.kvstore.cluster.ReplicaApi;
import com.example.kvstore.cluster.Transport;
import com.example.kvstore.model.NodeInfo;
import com.example.kvstore.model.StoredRecord;
import com.example.kvstore.node.PutCommand;
import com.example.kvstore.node.PutResult;
import com.example.kvstore.node.Unavailable;
import com.example.kvstore.node.WriteTimeout;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

import java.net.http.HttpClient;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Function;

/** Node-to-node calls as JSON over HTTP to the other node's /internal endpoints, each on a virtual thread. */
public final class HttpTransport implements Transport {

    private final RestClient.Builder builder;
    private final JdkClientHttpRequestFactory factory;
    private final Map<String, ReplicaApi> clients = new ConcurrentHashMap<>();
    private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();

    public HttpTransport(RestClient.Builder builder, Duration timeout) {
        this.builder = builder;
        this.factory = new JdkClientHttpRequestFactory(HttpClient.newBuilder().connectTimeout(timeout).build());
        this.factory.setReadTimeout(timeout);
    }

    @Override
    public <T> CompletableFuture<T> call(NodeInfo to, Function<ReplicaApi, T> op) {
        ReplicaApi client = clients.computeIfAbsent(to.id(), id -> new Client(builder.clone().requestFactory(factory).baseUrl(to.url())
                .defaultHeader(TargetCheck.HEADER, to.id()).build()));
        return CompletableFuture.supplyAsync(() -> op.apply(client), executor);
    }

    record WriteRequest(String key, StoredRecord record, String hintFor) {
    }

    record KeyRequest(String key) {
    }

    record GossipRequest(String from, Map<String, Heartbeat> heartbeats) {
    }

    record LeafRequest(String peerId, List<Integer> leaves) {
    }

    private record Client(RestClient http) implements ReplicaApi {

        @Override
        public void write(String key, StoredRecord record, String hintFor) {
            http.post().uri("/internal/write").body(new WriteRequest(key, record, hintFor)).retrieve().toBodilessEntity();
        }

        @Override
        public StoredRecord read(String key) {
            return http.post().uri("/internal/read").body(new KeyRequest(key)).retrieve().body(StoredRecord.class);
        }

        @Override
        public long digest(String key) {
            return http.post().uri("/internal/digest").body(new KeyRequest(key)).retrieve().body(Long.class);
        }

        @Override
        public Map<String, Heartbeat> gossip(String from, Map<String, Heartbeat> heartbeats) {
            return http.post().uri("/internal/gossip").body(new GossipRequest(from, heartbeats)).retrieve()
                    .body(new ParameterizedTypeReference<>() {
                    });
        }

        @Override
        public PutResult coordinatePut(PutCommand command) {
            return http.post().uri("/internal/coordinate-put").body(command).retrieve()
                    .onStatus(s -> s.value() == 503, (req, res) -> {
                        throw new Unavailable("forwarded put: home replica reports Unavailable");
                    })
                    .onStatus(s -> s.value() == 504, (req, res) -> {
                        throw new WriteTimeout(command.key(), 0, command.w());
                    })
                    .body(PutResult.class);
        }

        @Override
        public long[] merkleTree(String peerId) {
            return http.post().uri("/internal/merkle").body(new KeyRequest(peerId)).retrieve().body(long[].class);
        }

        @Override
        public Map<String, Long> leafDigests(String peerId, List<Integer> leaves) {
            return http.post().uri("/internal/leaf-digests").body(new LeafRequest(peerId, leaves)).retrieve()
                    .body(new ParameterizedTypeReference<>() {
                    });
        }
    }
}
