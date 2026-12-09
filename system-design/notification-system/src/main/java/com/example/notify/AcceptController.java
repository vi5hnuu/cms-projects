package com.example.notify;

import java.net.URI;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

/**
 * The send API for services (article 292): type + user + data, an Idempotency-Key, 202 Accepted.
 * X-Caller stands in for the caller's workload identity; the key is unique per caller.
 */
@RestController
public class AcceptController {
    private final Notifications notifications;

    AcceptController(Notifications notifications) {
        this.notifications = notifications;
    }

    public record SendRequest(String type, String userId, Map<String, Object> data, Instant expiresAt) {}

    public record Accepted(long id, String status) {}

    @PostMapping("/v1/notifications")
    ResponseEntity<Accepted> send(@RequestHeader("X-Caller") String caller,
                                  @RequestHeader("Idempotency-Key") String key,
                                  @RequestBody SendRequest request) {
        long id = notifications.accept(caller, key, request);
        return ResponseEntity.accepted().location(URI.create("/v1/notifications/" + id))
                .body(new Accepted(id, "accepted"));
    }

    public record DeliveryView(long id, String channel, String address, String lane, String state, String reason,
                               int attempts, Instant notBefore) {}

    public record NotificationView(long id, String type, String userId, List<DeliveryView> deliveries) {}

    @GetMapping("/v1/notifications/{id}")
    NotificationView get(@PathVariable long id) {
        return notifications.view(id);
    }
}
