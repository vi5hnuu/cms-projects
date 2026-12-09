package com.example.objectstore;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.net.URI;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class DataNodeTest {
    @TempDir Path dir;
    DataNode node;

    @AfterEach
    void stop() {
        if (node != null) node.stop();
    }

    @Test
    void verifiesTheChecksumOnEveryRead() throws IOException {
        node = DataNode.start(0, dir);
        DataNodeClient client = new DataNodeClient(URI.create("http://127.0.0.1:" + node.port()), Duration.ofSeconds(2));
        ObjectId id = ObjectId.random(Clock.systemUTC());
        String chunk = DataNodes.chunkName(id, 0, 2);

        assertThat(client.write(chunk, "first light".getBytes()).join()).isTrue();
        assertThat(client.read(chunk).join()).isEqualTo("first light".getBytes());

        Path file = dir.resolve(chunk);
        byte[] raw = Files.readAllBytes(file);
        raw[raw.length - 1] ^= 1;                              // one flipped bit on "disk"
        Files.write(file, raw);
        assertThat(client.read(chunk).join()).isNull();       // refused, not served
    }

    @Test
    void listsAndDeletesObjectIdsByBirthTime() throws IOException {
        node = DataNode.start(0, dir);
        DataNodeClient client = new DataNodeClient(URI.create("http://127.0.0.1:" + node.port()), Duration.ofSeconds(2));
        Instant t = Instant.parse("2026-03-06T00:00:00Z");
        ObjectId old = ObjectId.random(Clock.fixed(t, ZoneOffset.UTC));
        ObjectId young = ObjectId.random(Clock.fixed(t.plus(Duration.ofHours(30)), ZoneOffset.UTC));
        client.write(DataNodes.chunkName(old, 0, 0), new byte[]{1}).join();
        client.write(DataNodes.chunkName(old, 1, 0), new byte[]{2}).join();
        client.write(DataNodes.chunkName(young, 0, 0), new byte[]{3}).join();

        assertThat(client.objectIdsBornBefore(t.plus(Duration.ofHours(24)))).containsExactly(old);
        client.delete(old);
        assertThat(client.objectIdsBornBefore(t.plus(Duration.ofDays(9)))).containsExactly(young);
    }
}
