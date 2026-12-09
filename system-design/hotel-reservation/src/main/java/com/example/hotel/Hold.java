package com.example.hotel;

import java.time.Instant;
import java.time.LocalDate;

/** A reservation in status held: its rooms are counted in every night's reserved column until it expires. */
public record Hold(String reservationId, long hotelId, String roomType, LocalDate checkIn, LocalDate checkOut,
                   int rooms, Instant holdExpiresAt, long totalMinor, String currency) {
}
