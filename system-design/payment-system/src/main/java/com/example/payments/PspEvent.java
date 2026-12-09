package com.example.payments;

/**
 * One PSP event, verified: {@code id} is the webhook's message ID (the same on every redelivery),
 * {@code paymentId} our reference, {@code newStatus} what the PSP says the payment is now.
 */
public record PspEvent(String id, String paymentId, PaymentStatus newStatus, String pspRef) {

    /** The same facts learned by asking the PSP instead of from a webhook (the reconciler's path). */
    public static PspEvent lookup(PspPayment p) {
        return new PspEvent("lookup:" + p.id(), p.reference(), PaymentStatus.fromWire(p.status()), p.id());
    }
}
