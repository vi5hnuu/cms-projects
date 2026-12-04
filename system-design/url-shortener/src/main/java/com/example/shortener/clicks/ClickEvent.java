package com.example.shortener.clicks;

import java.time.Instant;

/**
 * One click as it leaves the redirect server: no IP address, no raw user agent (article 288).
 * visitor is a keyed hash of IP + user agent under a secret that changes daily; it is what a
 * unique-visitor sketch would consume (not aggregated in this project).
 */
public record ClickEvent(String code, Instant at, String country, boolean bot, String visitor) {}
