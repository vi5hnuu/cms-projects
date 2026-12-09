package com.example.notify;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.net.http.HttpResponse;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.testcontainers.kafka.KafkaContainer;

/** Article 293, deep dive 1: accepting needs only PostgreSQL; the outbox holds requests until Kafka is back. */
class OutboxIT extends IntegrationTest {
    @Autowired KafkaContainer kafka;

    @Test
    void acceptedRequestsSurviveAKafkaOutage() {
        String u = user();
        contact(u, "sms", "+1555" + u);
        var docker = kafka.getDockerClient();
        docker.pauseContainerCmd(kafka.getContainerId()).exec();
        long id;
        try {
            long started = System.nanoTime();
            HttpResponse<String> r = post("outage/" + u,
                    "{\"type\":\"security.sign_in_code\",\"user_id\":\"" + u + "\",\"data\":{\"code\":\"246810\"}}");
            assertThat(r.statusCode()).isEqualTo(202);
            assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(2));
            id = body(r).get("id").asLong();

            await().during(Duration.ofSeconds(3)).atMost(Duration.ofSeconds(5)).until(() ->
                    outboxRows(id) == 1 && deliveries(id).isEmpty());
        } finally {
            docker.unpauseContainerCmd(kafka.getContainerId()).exec();
        }
        awaitOne(id, "sent");
        assertThat(outboxRows(id)).isZero();
        assertThat(accepted("sms", "+1555" + u)).hasSize(1);
    }

    private long outboxRows(long notificationId) {
        return db.sql("SELECT count(*) FROM outbox WHERE payload = ?").param(String.valueOf(notificationId))
                .query(Long.class).single();
    }
}
