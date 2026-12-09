package com.example.notify;

import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

/**
 * One consumer per lane, each with its own thread and consumer group (the id): a bulk backlog or a slow
 * SMS provider fills only its own lane, and high-priority consumers never take bulk work (article 293, deep dive 2).
 */
@Component
public class LaneConsumers {
    private final DeliveryWorker worker;

    LaneConsumers(DeliveryWorker worker) {
        this.worker = worker;
    }

    @KafkaListener(id = "workers-push.high", topics = "push.high")
    @KafkaListener(id = "workers-push.normal", topics = "push.normal")
    @KafkaListener(id = "workers-push.bulk", topics = "push.bulk")
    @KafkaListener(id = "workers-sms.high", topics = "sms.high")
    @KafkaListener(id = "workers-sms.normal", topics = "sms.normal")
    @KafkaListener(id = "workers-email.high", topics = "email.high")
    @KafkaListener(id = "workers-email.normal", topics = "email.normal")
    @KafkaListener(id = "workers-email.bulk", topics = "email.bulk")
    void onTask(String deliveryId) {
        worker.handle(new DeliveryTask(Long.parseLong(deliveryId)));
    }
}
