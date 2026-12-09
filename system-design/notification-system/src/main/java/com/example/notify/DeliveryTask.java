package com.example.notify;

/** What a lane carries. Tasks may be published twice; the claim makes the second one a no-op. */
public record DeliveryTask(long deliveryId) {}
