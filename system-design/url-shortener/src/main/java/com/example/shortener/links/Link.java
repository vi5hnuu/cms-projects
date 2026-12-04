package com.example.shortener.links;

import java.time.Instant;

/** One row of the links table. */
public record Link(String code, String longUrl, long ownerId, boolean isAlias,
                   Instant createdAt, Instant expiresAt, LinkStatus status) {}
