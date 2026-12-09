package com.example.adclicks;

import java.time.Clock;
import java.time.LocalDate;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/** The click server's write path (stand-in: no token, no redirect) and the daily close. */
@RestController
class Api {
    private final KafkaTemplate<String, byte[]> kafka;
    private final DailyClose dailyClose;
    private final Clock clock;

    Api(KafkaTemplate<String, byte[]> kafka, DailyClose dailyClose, Clock clock) {
        this.kafka = kafka;
        this.dailyClose = dailyClose;
        this.clock = clock;
    }

    /**
     * Writes one click to clicks.raw, keyed by impression ID (the event time is in the click),
     * and answers only after Kafka acknowledged it (acks=all). Without a clickId the click server assigns
     * one; sending a clickId again plays a resent copy from the spool.
     */
    @PostMapping("/clicks")
    @ResponseStatus(HttpStatus.ACCEPTED)
    Map<String, String> click(@RequestBody Click in) {
        if (in.impressionId() == null) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "impressionId is required");
        Click c = new Click(in.clickId() != null ? in.clickId() : UUID.randomUUID().toString(), in.impressionId(),
                in.adId(), in.country(), in.device(), in.priceMicros(),
                in.eventTime() != null ? in.eventTime() : clock.instant(), in.invalidReason(), null);
        try {
            kafka.send(new ProducerRecord<>("clicks.raw", c.impressionId(), Json.bytes(c))).get(5, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        } catch (ExecutionException | TimeoutException e) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Kafka did not acknowledge the click");
        }
        return Map.of("clickId", c.clickId());
    }

    @PostMapping("/days/{day}/close")
    DailyClose.Result close(@PathVariable @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate day) {
        return dailyClose.close(day);
    }

    @PostMapping("/days/{day}/adjustments")
    Map<String, Integer> adjustments(@PathVariable @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate day) {
        return Map.of("inserted", dailyClose.adjust(day));
    }
}
