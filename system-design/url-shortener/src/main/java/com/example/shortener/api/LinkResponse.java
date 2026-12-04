package com.example.shortener.api;

import com.example.shortener.links.Link;
import java.time.Instant;

/** The link resource as the API returns it (snake_case on the wire). */
public record LinkResponse(String code, String shortUrl, String longUrl, Instant createdAt, Instant expiresAt, String status) {
    static LinkResponse of(Link l, String shortBaseUrl) {
        return new LinkResponse(l.code(), shortBaseUrl + "/" + l.code(), l.longUrl(), l.createdAt(), l.expiresAt(), l.status().db());
    }
}
