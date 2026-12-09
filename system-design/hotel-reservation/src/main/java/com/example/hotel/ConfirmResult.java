package com.example.hotel;

import org.springframework.http.HttpStatus;

/** The answer to :confirm, with the HTTP status of article 331's table. */
public record ConfirmResult(String reservationId, Outcome outcome, String confirmationCode) {
    public enum Outcome {
        CONFIRMED(HttpStatus.OK, "confirmed"),
        CONFIRMING(HttpStatus.ACCEPTED, "confirming"),             // outcome unknown: poll GET
        DECLINED(HttpStatus.PAYMENT_REQUIRED, "payment-declined"),  // the hold stays: try another card
        IN_PROGRESS(HttpStatus.CONFLICT, "confirm-in-progress"),    // same key, first call not finished
        HOLD_EXPIRED(HttpStatus.CONFLICT, "hold-expired"),
        CANCELLED(HttpStatus.CONFLICT, "cancelled");

        public final HttpStatus http;
        public final String type;

        Outcome(HttpStatus http, String type) {
            this.http = http;
            this.type = type;
        }
    }

    /** A repeated confirm key: answer from the attempt's stored state. */
    public static ConfirmResult of(Attempt a) {
        Outcome outcome = switch (a.state()) {
            case "approved" -> Outcome.CONFIRMED;
            case "declined" -> Outcome.DECLINED;
            case "cancelled" -> Outcome.HOLD_EXPIRED;
            default -> Outcome.IN_PROGRESS;                           // 'sent': still waiting for the provider
        };
        return new ConfirmResult(a.reservationId(), outcome, a.confirmationCode());
    }

    public static ConfirmResult stillConfirming(Attempt a) {
        return new ConfirmResult(a.reservationId(), Outcome.CONFIRMING, null);
    }

    /** Somebody else settled first: answer with where the reservation is now. */
    public static ConfirmResult current(Reservation r) {
        Outcome outcome = switch (r.status()) {
            case "confirmed" -> Outcome.CONFIRMED;
            case "confirming" -> Outcome.CONFIRMING;
            case "held" -> Outcome.DECLINED;
            case "cancelled" -> Outcome.CANCELLED;
            default -> Outcome.HOLD_EXPIRED;
        };
        return new ConfirmResult(r.reservationId(), outcome, r.confirmationCode());
    }
}
