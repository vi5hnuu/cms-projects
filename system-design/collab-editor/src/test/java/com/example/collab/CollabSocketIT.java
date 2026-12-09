package com.example.collab;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.time.Duration;
import java.util.Random;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.client.RestClient;

/** End to end over WebSockets: three people typing into one document at once end with one text. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = "collab.snapshot-every=5")
@Import(Postgres.class)
class CollabSocketIT {
    @LocalServerPort int port;
    @Autowired JdbcClient jdbc;

    @Test
    void concurrentEditorsConvergeOnTheStoredText() throws Exception {
        String d = Docs.create(jdbc, "priya:editor", "lukas:editor", "wen:editor");
        TestClient[] clients = {
                TestClient.join(port, d, "priya", Docs.clientId("priya")),
                TestClient.join(port, d, "lukas", Docs.clientId("lukas")),
                TestClient.join(port, d, "wen", Docs.clientId("wen"))};
        for (TestClient c : clients) await().until(c::joined);

        // Each types 60 random edits as fast as it can, on its own thread, never waiting for the others.
        Thread[] typists = new Thread[clients.length];
        for (int i = 0; i < clients.length; i++) {
            TestClient c = clients[i];
            Random rnd = new Random(100 + i);
            typists[i] = Thread.ofVirtual().start(() -> { for (int k = 0; k < 60; k++) c.randomEdit(rnd); });
        }
        for (Thread t : typists) t.join();

        await().atMost(Duration.ofSeconds(20)).until(() -> {
            for (TestClient c : clients) if (!c.unacked.isEmpty()) return false;
            return clients[0].text().equals(clients[1].text()) && clients[1].text().equals(clients[2].text());
        });
        var stored = RestClient.create("http://localhost:" + port).get().uri("/v1/documents/{id}", d)
                .retrieve().body(DocumentController.View.class);
        assertThat(stored.seq()).isEqualTo(180);                    // every edit stored once, gap-free
        assertThat(stored.text()).isEqualTo(clients[0].text()).isNotEmpty();
        for (TestClient c : clients) c.close();
    }
}
