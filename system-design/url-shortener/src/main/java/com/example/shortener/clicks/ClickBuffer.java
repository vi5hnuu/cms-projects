package com.example.shortener.clicks;

import com.example.shortener.AppProperties;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.servlet.http.HttpServletRequest;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * Article 288's bounded buffer between the redirect and Kafka. The redirect only offers an event
 * to an in-memory queue; a background task ships batches. If Kafka is down, the queue fills and
 * new events are dropped and counted in clicks.dropped: statistics may lose events in an outage,
 * redirects may not slow down.
 */
@Component
public class ClickBuffer {
    static final String TOPIC = "clicks";

    private final BlockingQueue<ClickEvent> buffer;
    private final ClickEvents events;
    private final HttpServletRequest request;   // a proxy to the current request
    private final KafkaTemplate<String, String> kafka;
    private final JsonMapper json;
    private final Counter dropped;

    public ClickBuffer(ClickEvents events, HttpServletRequest request, KafkaTemplate<String, String> kafka,
                       JsonMapper json, AppProperties props, MeterRegistry meters) {
        this.buffer = new ArrayBlockingQueue<>(props.clickBufferCapacity());   // 100_000 by default
        this.events = events;
        this.request = request;
        this.kafka = kafka;
        this.json = json;
        this.dropped = meters.counter("clicks.dropped");
    }

    public void emit(String code) {
        ClickEvent e = events.from(code, request);       // country, bot flag, visitor hash; the IP stops here
        if (!buffer.offer(e)) dropped.increment();        // full: lose the event, never delay the redirect
    }

    @Scheduled(fixedDelay = 200)
    void ship() {
        List<ClickEvent> batch = new ArrayList<>(5_000);
        buffer.drainTo(batch, 5_000);
        for (int i = 0; i < batch.size(); i++) {
            if (!send(batch.get(i))) {                 // broker unreachable: count the rest, don't stall on each
                dropped.increment(batch.size() - i);
                return;
            }
        }
    }

    /**
     * Keyed by code: one link, one partition. False if the send failed at once (no broker metadata
     * within max.block.ms); a send that fails later is counted in its callback.
     */
    private boolean send(ClickEvent e) {
        CompletableFuture<?> sent;
        try {
            sent = kafka.send(TOPIC, e.code(), json.writeValueAsString(e));
        } catch (RuntimeException unreachable) {
            return false;
        }
        if (sent.isCompletedExceptionally()) return false;
        sent.whenComplete((ok, err) -> { if (err != null) dropped.increment(); });
        return true;
    }
}
