package com.example.payments;

import java.util.List;

/** A payment as stored: amounts in minor units of {@code currency}. */
public record Payment(String paymentId, long buyerId, String checkoutId, String requestHash, long amountMinor,
                      String currency, PaymentStatus status, String pspRef, String clientSecret,
                      List<PaymentOrder> orders) {
}
