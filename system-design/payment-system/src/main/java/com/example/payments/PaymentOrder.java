package com.example.payments;

/** One seller's share of a payment; {@code feeMinor} is the marketplace's commission. */
public record PaymentOrder(String orderId, long sellerId, long amountMinor, long feeMinor) {
}
