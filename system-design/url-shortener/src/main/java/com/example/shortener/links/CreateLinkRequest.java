package com.example.shortener.links;

import java.time.Instant;

/** Body of POST /v1/links (snake_case on the wire: long_url, alias, expires_at). */
public record CreateLinkRequest(String longUrl, String alias, Instant expiresAt) {}
