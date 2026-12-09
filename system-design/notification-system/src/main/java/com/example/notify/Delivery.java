package com.example.notify;

import java.time.Instant;
import java.util.Map;

/** A claimed delivery with everything the worker needs: one message to one address. */
public record Delivery(long id, long notificationId, long contactId, String userId, String type, String category,
                       String channel, String provider, String lane, String address, String locale,
                       Map<String, Object> data, int attempts, Instant expiresAt) {}
