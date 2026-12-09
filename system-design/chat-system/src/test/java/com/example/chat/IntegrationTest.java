package com.example.chat;

import static org.awaitility.Awaitility.await;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicLong;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import tools.jackson.databind.json.JsonMapper;

/**
 * Base of every integration test: identical annotations, so Spring caches one context and one pair of
 * containers. Each test creates its own users and conversations, so tests never share rows.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = "chat.gateway-id=gw-test")
@Import(Containers.class)
abstract class IntegrationTest {
    private static final AtomicLong IDS = new AtomicLong();

    @LocalServerPort int port;
    @Autowired JdbcClient db;
    @Autowired JsonMapper json;
    @Autowired SendService sendService;
    @Autowired DeviceRegistry registry;
    @Autowired FanOutWorker worker;
    @Autowired Notifications notifications;
    @MockitoSpyBean SyncService sync;   // a real bean; one test injects a message during a sync

    /** A user with a phone and a laptop. */
    record User(String id, String phone, String laptop) {
    }

    User newUser(String name) {
        long n = IDS.incrementAndGet();
        User u = new User("u-t" + n, "d-t" + n + "p", "d-t" + n + "l");
        db.sql("INSERT INTO users (user_id, name) VALUES (?, ?)").params(u.id(), name).update();
        db.sql("INSERT INTO devices (device_id, user_id) VALUES (?, ?), (?, ?)")
                .params(u.phone(), u.id(), u.laptop(), u.id()).update();
        return u;
    }

    String newConversation(User... members) {
        String conv = "c-t" + IDS.incrementAndGet();
        db.sql("INSERT INTO conversations (conversation_id, kind) VALUES (?, ?)")
                .params(conv, members.length == 2 ? "direct" : "group").update();
        for (User m : members)
            db.sql("INSERT INTO members (conversation_id, user_id) VALUES (?, ?)").params(conv, m.id()).update();
        return conv;
    }

    Accepted send(User from, String device, String conv, String clientMsgId, String body) {
        return sendService.send(new SendCommand(conv, from.id(), device, clientMsgId, "text", null, body));
    }

    TestDevice connect(String device, long syncedVersion) {
        return TestDevice.connect(port, json, device, syncedVersion);
    }

    long count(String sql, Object... params) {
        return db.sql(sql).params(params).query(Long.class).single();
    }

    long version(User u) {
        return count("SELECT version FROM users WHERE user_id = ?", u.id());
    }

    /** Waits until the relay has handed every stored message to the fan-out worker. */
    void awaitFanOut() {
        await().atMost(Duration.ofSeconds(10)).until(() -> count("SELECT count(*) FROM outbox") == 0);
    }

    List<PushRequest> pushes(String conv) {
        return notifications.requested().stream().filter(p -> p.conversationId().equals(conv)).toList();
    }

    /** Runs the tasks on virtual threads released at the same instant; returns each task's result or error. */
    static <T> List<Object> concurrently(List<Callable<T>> tasks) throws InterruptedException {
        CountDownLatch start = new CountDownLatch(1);
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<T>> futures = new ArrayList<>();
            for (Callable<T> task : tasks) futures.add(pool.submit(() -> {
                start.await();
                return task.call();
            }));
            start.countDown();
            List<Object> results = new ArrayList<>();
            for (Future<T> f : futures) {
                try {
                    results.add(f.get());
                } catch (ExecutionException e) {
                    results.add(e.getCause());
                }
            }
            return results;
        }
    }
}
