package com.example.feed;

import java.time.Instant;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;

/**
 * Base of every integration test: identical annotations, so Spring caches one context and one pair of
 * containers. Each test builds its own people (article 295's cast with a unique suffix), so tests never
 * share rows or Redis keys. The relay and the worker run only when a test calls fanout().
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(Containers.class)
@ActiveProfiles("test")
abstract class IntegrationTest {
    static final Instant START = Instant.parse("2026-12-09T10:00:00Z");
    private static final AtomicLong IDS = new AtomicLong(100);

    @Autowired TestClock clock;
    @Autowired JdbcClient db;
    @Autowired PostService posts;
    @Autowired FeedService feed;
    @Autowired FeedStore feeds;
    @Autowired GraphChanges graph;
    @Autowired OutboxRelay relay;
    @Autowired FanoutWorker worker;
    @Autowired Lanes lanes;

    @BeforeEach
    void startClean() {
        clock.set(START);
        fanout();                      // nothing left over from another test
    }

    /** Article 295's people: Mira with friends Tomás, Jun and Ren (blocked by Mira), close-friends list = Tomás; Ola is a stranger. */
    record Cast(String mira, String tomas, String jun, String ola, String ren, long closeFriends) {
    }

    Cast cast() {
        long n = IDS.incrementAndGet();
        Cast c = new Cast(user("mira" + n), user("tomas" + n), user("jun" + n), user("ola" + n), user("ren" + n), n);
        friends(c.mira(), c.tomas());
        friends(c.mira(), c.jun());
        friends(c.mira(), c.ren());
        db.sql("INSERT INTO lists VALUES (?, ?, 'close friends')").params(n, c.mira()).update();
        db.sql("INSERT INTO list_members VALUES (?, ?)").params(n, c.tomas()).update();
        db.sql("INSERT INTO blocks VALUES (?, ?)").params(c.mira(), c.ren()).update();
        return c;
    }

    String user(String id) {
        db.sql("INSERT INTO users VALUES (?, ?)").params(id, id).update();
        return id;
    }

    /** A page with no followers yet (pushed). */
    String page(String name) {
        String id = "p-" + name + IDS.incrementAndGet();
        db.sql("INSERT INTO pages (page_id, name) VALUES (?, ?)").params(id, name).update();
        return id;
    }

    /** Setup only: a friendship without the backfill task the API would queue. */
    void friends(String a, String b) {
        db.sql("INSERT INTO friendships VALUES (?, ?), (?, ?)").params(a, b, b, a).update();
    }

    long post(String author, Audience audience, String text) {
        return posts.publish(author, text, audience, null).postId();
    }

    long listPost(String author, long list, String text) {
        return posts.publish(author, text, Audience.LIST, list).postId();
    }

    /** Runs the outbox relay and then every lane until all are empty. */
    void fanout() {
        while (relay.runOnce() > 0) {
            // route everything pending
        }
        while (worker.runOnce()) {
            // drain fresh, late, changes
        }
    }

    /** Post IDs in feed:{user}, newest first. */
    List<Long> stored(String user) {
        return feeds.feed(user).stream().map(FeedEntry::postId).toList();
    }

    static List<Long> ids(FeedPage page) {
        return page.items().stream().map(i -> Long.parseLong(i.post().id())).toList();
    }

    List<Long> latest(String viewer) {
        return ids(feed.read(viewer, "latest", 50, null));
    }

    List<Long> ranked(String viewer) {
        return ids(feed.read(viewer, "ranked", 50, null));
    }
}
