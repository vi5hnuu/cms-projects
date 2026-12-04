package com.example.shortener.codes;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.shortener.Containers;
import com.example.shortener.TestClock;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;

/** Article 215's block allocator: several servers claiming blocks concurrently never share an ID. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(Containers.class)
@ActiveProfiles("test")
class IdBlocksIT {
    @Autowired JdbcClient db;
    @Autowired HighWaterMark highWater;
    @Autowired TestClock clock;

    @Test
    void fourServersHandOutDisjointIdsAndClaimOneBlockAtATime() throws Exception {
        List<IdBlocks> servers = List.of(new IdBlocks(db, highWater, 50), new IdBlocks(db, highWater, 50),
                new IdBlocks(db, highWater, 50), new IdBlocks(db, highWater, 50));
        long before = nextId();
        Set<Long> ids = ConcurrentHashMap.newKeySet();
        try (var pool = Executors.newFixedThreadPool(8)) {
            List<Future<?>> work = new java.util.ArrayList<>();
            for (int t = 0; t < 8; t++) {
                IdBlocks server = servers.get(t % 4);
                work.add(pool.submit(() -> { for (int i = 0; i < 1_000; i++) assertThat(ids.add(server.next())).isTrue(); }));
            }
            for (Future<?> f : work) f.get();
        }
        assertThat(ids).hasSize(8_000);
        // 8,000 IDs from blocks of 50: at least 160 claims, plus at most one early claim per server.
        long claimed = nextId() - before;
        assertThat(claimed).isBetween(8_000L, 8_000L + 4 * 2 * 50);
        // Every handed-out ID is below the high-water mark, so its code passes the "could exist" check.
        assertThat(ids.stream().allMatch(highWater::mayHaveIssued)).isTrue();
    }

    @Test
    void aServerThatDidNotClaimTheBlockLearnsOfItWithinASecond() {
        HighWaterMark serverA = new HighWaterMark(db, clock);          // e.g. a redirect server that just started
        long id = new IdBlocks(db, new HighWaterMark(db, clock), 50).next();   // server B creates a link
        assertThat(serverA.mayHaveIssued(id)).isTrue();                 // first check reads the table
        assertThat(serverA.mayHaveIssued(id + 1_000_000)).isFalse();    // never issued: 404 without a lookup

        long later = new IdBlocks(db, new HighWaterMark(db, clock), 50).next();  // server C claims a new block
        assertThat(serverA.mayHaveIssued(later)).isFalse();             // cached value, read less than 1 s ago
        clock.advance(Duration.ofSeconds(1));
        assertThat(serverA.mayHaveIssued(later)).isTrue();              // re-read at most once a second
    }

    private long nextId() {
        return db.sql("SELECT next_id FROM id_blocks WHERE name = 'links'").query(Long.class).single();
    }
}
