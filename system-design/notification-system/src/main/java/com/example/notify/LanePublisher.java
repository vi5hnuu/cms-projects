package com.example.notify;

import java.util.concurrent.TimeUnit;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;

/** Puts a delivery task on its lane. A task is just the delivery ID; the database holds the rest. */
@Component
public class LanePublisher {
    private final KafkaTemplate<String, String> kafka;

    LanePublisher(KafkaTemplate<String, String> kafka) {
        this.kafka = kafka;
    }

    public void publish(long deliveryId, String lane) {
        try {
            kafka.send(lane, String.valueOf(deliveryId), String.valueOf(deliveryId)).get(10, TimeUnit.SECONDS);
        } catch (Exception e) {
            // The row stays 'queued'; the scheduler republishes queued rows nobody claimed within a minute.
            throw new IllegalStateException("could not publish delivery " + deliveryId + " to " + lane, e);
        }
    }
}
