package com.example.filesync;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/** The long poll over real HTTP: answered by a commit, answered at once when behind, empty on timeout. */
class WaitIT extends IntegrationTest {
    @Autowired NamespaceHeads heads;

    @Test
    void aWaitingDeviceIsWokenByACommit() throws Exception {
        long ns = newNamespace(), other = newNamespace();
        int before = heads.waiting();
        var wait = CompletableFuture.supplyAsync(() -> call("GET", "/v1/changes:wait?cursors=" + other + ":0," + ns + ":0&timeout=60", null));
        await().atMost(Duration.ofSeconds(10)).until(() -> heads.waiting() > before);   // registered

        byte[] b = bytes(41, 100);
        upload(ns, b);
        commit(ns, null, "/a.txt", 0, "laptop", Blocks.sha256(b));

        Reply woken = wait.get(5, TimeUnit.SECONDS);                  // long before the 60-second timeout
        assertThat(strings(woken.body().get("changed"))).containsExactly(Long.toString(ns));
        await().atMost(Duration.ofSeconds(5)).until(() -> heads.waiting() == before);  // unregistered
    }

    @Test
    void aDeviceThatIsBehindIsAnsweredAtOnce() {
        long ns = newNamespace();
        byte[] b = bytes(42, 100);
        upload(ns, b);
        commit(ns, null, "/b.txt", 0, "laptop", Blocks.sha256(b));
        long start = System.nanoTime();
        Reply reply = call("GET", "/v1/changes:wait?cursors=" + ns + ":0&timeout=60", null);
        assertThat(strings(reply.body().get("changed"))).containsExactly(Long.toString(ns));
        assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(5));
    }

    @Test
    void aQuietWaitTimesOutWithAnEmptyAnswer() {
        long ns = newNamespace();
        long start = System.nanoTime();
        Reply reply = call("GET", "/v1/changes:wait?cursors=" + ns + ":0&timeout=1", null);
        assertThat(reply.status()).isEqualTo(200);
        assertThat(reply.body().get("changed").isEmpty()).isTrue();
        assertThat(Duration.ofNanos(System.nanoTime() - start)).isBetween(Duration.ofMillis(1000), Duration.ofMillis(3000));
    }
}
