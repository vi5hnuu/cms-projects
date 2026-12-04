package com.example.kvstore.web;

import com.example.kvstore.KvStoreApplication;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.http.HttpStatusCode;
import org.springframework.web.client.RestClient;

import java.io.IOException;
import java.net.ServerSocket;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Six complete Spring Boot nodes (zones a, b, c) in one JVM, talking JSON over real HTTP on localhost, with
 * their background jobs running: the same wiring the Docker Compose cluster uses.
 */
class HttpClusterIT {

    @TempDir
    static Path dir;
    static final Map<String, Integer> PORTS = new LinkedHashMap<>();
    static final Map<String, ConfigurableApplicationContext> NODES = new LinkedHashMap<>();
    static String clusterSpec;
    final RestClient http = RestClient.create();

    @BeforeAll
    static void startCluster() throws IOException {
        String[] zones = {"zone-a", "zone-a", "zone-b", "zone-b", "zone-c", "zone-c"};
        List<String> spec = new ArrayList<>();
        for (int i = 1; i <= 6; i++) {
            try (ServerSocket s = new ServerSocket(0)) {
                PORTS.put("n" + i, s.getLocalPort());
            }
            spec.add("n" + i + "@" + zones[i - 1] + "=http://localhost:" + PORTS.get("n" + i));
        }
        clusterSpec = String.join(",", spec);
        for (String id : PORTS.keySet()) {
            NODES.put(id, boot(id));
        }
    }

    static ConfigurableApplicationContext boot(String id) {
        return new SpringApplicationBuilder(KvStoreApplication.class).run(
                "--server.port=" + PORTS.get(id),
                "--kv.node-id=" + id,
                "--kv.cluster=" + clusterSpec,
                "--kv.data-dir=" + dir.resolve(id),
                "--kv.gossip-interval-ms=100",
                "--kv.hint-replay-interval-ms=200",
                "--spring.main.banner-mode=off",
                "--logging.level.root=WARN");
    }

    @AfterAll
    static void stopCluster() {
        NODES.values().forEach(ConfigurableApplicationContext::close);
    }

    String url(String node, String path) {
        return "http://localhost:" + PORTS.get(node) + path;
    }

    @SuppressWarnings("unchecked")
    Map<String, Object> put(String node, String key, Map<String, Object> body) {
        return http.put().uri(url(node, "/kv/" + key)).body(body).retrieve().body(Map.class);
    }

    @SuppressWarnings("unchecked")
    Map<String, Object> get(String node, String key) {
        return http.get().uri(url(node, "/kv/" + key)).retrieve().onStatus(HttpStatusCode::is4xxClientError, (q, r) -> {
        }).body(Map.class);
    }

    @SuppressWarnings("unchecked")
    Map<String, Object> status(String node) {
        return http.get().uri(url(node, "/admin/status")).retrieve().body(Map.class);
    }

    @SuppressWarnings("unchecked")
    List<String> preferenceList(String key) {
        return http.get().uri(url("n1", "/admin/preference-list/" + key)).retrieve().body(List.class)
                .stream().map(s -> s.toString().split(" ")[0]).toList();
    }

    static void await(Supplier<Boolean> condition, Duration max) throws InterruptedException {
        long deadline = System.nanoTime() + max.toNanos();
        while (!condition.get()) {
            if (System.nanoTime() > deadline) {
                throw new AssertionError("condition not met within " + max);
            }
            Thread.sleep(50);
        }
    }

    @SuppressWarnings("unchecked")
    boolean sees(String observer, String node, String state) {
        return state.equals(((Map<String, String>) status(observer).get("membership")).get(node));
    }

    @Test
    void aNodeRefusesNodeToNodeRequestsMeantForAnotherNode() {
        // As when a restarted container gets another node's old IP address: n1 receives a hint replay for n2.
        int status = http.post().uri(url("n1", "/internal/write")).header("X-Kv-Target", "n2")
                .body(Map.of("key", "misdirected", "record", Map.of("siblings", List.of(), "context", Map.of("counters", Map.of()))))
                .exchange((q, r) -> r.getStatusCode().value());
        assertThat(status).isEqualTo(421);
        int local = http.get().uri(url("n1", "/admin/local/misdirected")).exchange((q, r) -> r.getStatusCode().value());
        assertThat(local).isEqualTo(404);
    }

    @Test
    void writesSiblingsHintsAndRepairWorkOverHttp() throws Exception {
        // Any node coordinates; a quorum read through another node returns the write.
        put("n1", "shadow:m-4471:reported", Map.of("value", "seq 42", "timestamp", 1_900));
        assertThat(get("n4", "shadow:m-4471:reported").get("values")).isEqualTo(List.of("seq 42"));

        // Version-vector key: two writes with the same (empty) context become siblings; the context merges them.
        String desired = "shadow:m-4471:desired";
        put("n2", desired, Map.of("value", "cmd-17"));
        put("n5", desired, Map.of("value", "cmd-18"));
        Map<String, Object> read = get("n3", desired);
        assertThat((List<String>) read.get("values")).containsExactlyInAnyOrder("cmd-17", "cmd-18");
        put("n6", desired, Map.of("value", "cmd-17+18", "context", read.get("context")));
        assertThat(get("n1", desired).get("values")).isEqualTo(List.of("cmd-17+18"));

        // Stop a home replica: once gossip judges it down, writes go to a fallback with a hint.
        String key = "receipt:u-90";
        List<String> home = preferenceList(key);
        String victim = home.get(2);
        String coordinator = home.getFirst();
        NODES.remove(victim).close();
        await(() -> sees(coordinator, victim, "down"), Duration.ofSeconds(30));
        Map<String, Object> result = put(coordinator, key, Map.of("value", "upload 90", "ttlSeconds", 172_800));
        assertThat((List<String>) result.get("sentTo")).anyMatch(s -> s.contains("hint for " + victim));

        // Restart it on the same data directory: hints are replayed by the fallback's background job.
        NODES.put(victim, boot(victim));
        await(() -> {
            Map<String, Object> local = http.get().uri(url(victim, "/admin/local/" + key)).retrieve()
                    .onStatus(HttpStatusCode::is4xxClientError, (q, r) -> {
                    }).body(Map.class);
            return local != null && local.containsKey("siblings");
        }, Duration.ofSeconds(30));
        assertThat(get(victim, key).get("values")).isEqualTo(List.of("upload 90"));

        // Merkle repair over HTTP: nothing differs after hints were replayed.
        List<Map<String, Object>> repair = http.post().uri(url(victim, "/admin/repair")).retrieve().body(List.class);
        assertThat(repair).hasSize(5).allSatisfy(s -> assertThat(s.get("keysRepaired")).isEqualTo(0));
    }
}
