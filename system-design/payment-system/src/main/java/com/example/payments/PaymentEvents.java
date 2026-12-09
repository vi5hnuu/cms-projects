package com.example.payments;

/** The payment-events messages other services (orders, emails, analytics) would consume. */
public final class PaymentEvents {
    private PaymentEvents() {
    }

    public static OutboxMessage changed(Payment p) {
        return new OutboxMessage("payment-events", p.paymentId(), """
                {"type": "payment.%s", "payment_id": "%s", "status": "%s", "amount": %d, "currency": "%s"}"""
                .formatted(p.status().wire(), p.paymentId(), p.status().wire(), p.amountMinor(), p.currency()));
    }
}
