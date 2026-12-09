package com.example.hotel;

import java.time.Instant;
import java.time.LocalDate;

/** A reservation row as GET /v1/reservations/{id} shows it. */
public record Reservation(String reservationId, String status, long hotelId, String roomType, LocalDate checkIn,
                          LocalDate checkOut, int rooms, long totalMinor, String currency, Instant holdExpiresAt,
                          String confirmationCode) {
}
