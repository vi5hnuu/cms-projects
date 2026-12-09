package com.example.hotel;

/** What the payment provider said. Only APPROVED and DECLINED are final; the rest mean "we don't know yet". */
public record PaymentOutcome(Status status, String paymentId) {
    public enum Status { APPROVED, DECLINED, PENDING, UNKNOWN }

    public static PaymentOutcome approved(String paymentId) { return new PaymentOutcome(Status.APPROVED, paymentId); }
    public static PaymentOutcome declined() { return new PaymentOutcome(Status.DECLINED, null); }
    public static PaymentOutcome pending() { return new PaymentOutcome(Status.PENDING, null); }
    public static PaymentOutcome unknown() { return new PaymentOutcome(Status.UNKNOWN, null); }
}
