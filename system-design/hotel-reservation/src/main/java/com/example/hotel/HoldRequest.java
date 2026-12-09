package com.example.hotel;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.HexFormat;

/**
 * "Hold these rooms of one room type for these nights". The course's API carries a signed offer
 * instead (article 331); here the stay comes in directly, since offers aren't the point.
 */
public record HoldRequest(long hotelId, String roomType, LocalDate checkIn, LocalDate checkOut, int rooms) {
    public HoldRequest {
        if (roomType == null || roomType.isBlank()) throw new IllegalArgumentException("room_type is required");
        if (checkIn == null || checkOut == null || !checkOut.isAfter(checkIn))
            throw new IllegalArgumentException("check_out must be after check_in");
        if (ChronoUnit.DAYS.between(checkIn, checkOut) > 30) throw new IllegalArgumentException("at most 30 nights");
        if (rooms < 1 || rooms > 9) throw new IllegalArgumentException("rooms must be 1 to 9");
    }

    /** Nights in the stay: check_in up to, not including, check_out. One inventory row each. */
    public int nights() {
        return (int) ChronoUnit.DAYS.between(checkIn, checkOut);
    }

    /** What the idempotency key is bound to: the same key with another fingerprint is a client bug (422). */
    public String fingerprint() {
        String canonical = hotelId + "|" + roomType + "|" + checkIn + "|" + checkOut + "|" + rooms;
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(canonical.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
