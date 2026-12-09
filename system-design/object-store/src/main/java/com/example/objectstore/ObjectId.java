package com.example.objectstore;

import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.util.UUID;

/**
 * The name of one immutable set of bytes. Never reused, and it carries its birth time in the first 48 bits
 * (laid out like a UUIDv7), so the commit deadline and the orphan sweeper can tell its age without a lookup.
 */
public record ObjectId(UUID uuid) {
    private static final SecureRandom RANDOM = new SecureRandom();

    public static ObjectId random(Clock clock) {
        long hi = (clock.millis() << 16) | 0x7000L | (RANDOM.nextInt() & 0x0FFF);         // time, version 7, random
        long lo = (RANDOM.nextLong() & 0x3FFF_FFFF_FFFF_FFFFL) | 0x8000_0000_0000_0000L;  // variant, random
        return new ObjectId(new UUID(hi, lo));
    }

    public static ObjectId parse(String text) {
        return new ObjectId(UUID.fromString(text));
    }

    public Instant bornAt() {
        return Instant.ofEpochMilli(uuid.getMostSignificantBits() >>> 16);
    }

    @Override
    public String toString() {
        return uuid.toString();
    }
}
