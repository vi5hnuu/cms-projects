package com.example.wallet;

/** One POST /v1/transfers request: amount in cents (EUR). */
public record TransferCommand(String from, String to, long amount, String idempotencyKey) {}
