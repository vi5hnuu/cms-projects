package com.example.hotel;

import java.net.URI;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

/**
 * The booking API of article 331, minus search, offers, partners and staff tools. There is no login: the
 * X-Customer-Id header stands in for the authenticated customer and scopes the idempotency keys.
 */
@RestController
class ReservationController {
    private final BookingService booking;
    private final ConfirmService confirm;
    private final Reservations reservations;

    ReservationController(BookingService booking, ConfirmService confirm, Reservations reservations) {
        this.booking = booking;
        this.confirm = confirm;
        this.reservations = reservations;
    }

    @PostMapping("/v1/reservations")
    ResponseEntity<Map<String, Object>> hold(@RequestHeader(name = "X-Customer-Id", defaultValue = "demo") String customer,
                                             @RequestHeader("Idempotency-Key") String key,
                                             @RequestBody HoldRequest request) {
        Hold h = booking.hold("customer:" + customer, key, request);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("reservation_id", h.reservationId());
        body.put("status", "held");
        body.put("hold_expires_at", h.holdExpiresAt());
        body.put("total", Map.of("amount_minor", h.totalMinor(), "currency", h.currency()));
        return ResponseEntity.created(URI.create("/v1/reservations/" + h.reservationId())).body(body);
    }

    record ConfirmRequest(String paymentMethod) { }

    @PostMapping("/v1/reservations/{id}:confirm")
    ResponseEntity<?> confirm(@RequestHeader(name = "X-Customer-Id", defaultValue = "demo") String customer,
                              @RequestHeader("Idempotency-Key") String key,
                              @PathVariable String id, @RequestBody ConfirmRequest request) {
        ConfirmResult r = confirm.confirm("customer:" + customer, key, id, request.paymentMethod());
        return switch (r.outcome()) {
            case CONFIRMED -> ResponseEntity.ok(Map.of("reservation_id", id, "status", "confirmed",
                    "confirmation_code", r.confirmationCode()));
            case CONFIRMING -> ResponseEntity.accepted().body(Map.of("reservation_id", id, "status", "confirming",
                    "poll", "/v1/reservations/" + id));
            default -> problem(r.outcome().http, r.outcome().type, switch (r.outcome()) {
                case DECLINED -> "Payment declined; the hold stays until it expires, try another card";
                case IN_PROGRESS -> "This confirm is still in progress; poll GET /v1/reservations/" + id;
                case CANCELLED -> "The reservation was cancelled";
                default -> "The hold has expired; the rooms went back on sale";
            });
        };
    }

    @PostMapping("/v1/reservations/{id}:cancel")
    Reservation cancel(@PathVariable String id) {
        return reservations.cancel(id);
    }

    @GetMapping("/v1/reservations/{id}")
    Reservation get(@PathVariable String id) {
        return reservations.find(id)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "not-found", "No reservation " + id));
    }

    static ResponseEntity<ProblemDetail> problem(HttpStatus status, String type, String detail) {
        ProblemDetail p = ProblemDetail.forStatusAndDetail(status, detail);
        p.setType(URI.create("https://api.example.org/problems/" + type));
        return ResponseEntity.status(status).body(p);
    }
}
