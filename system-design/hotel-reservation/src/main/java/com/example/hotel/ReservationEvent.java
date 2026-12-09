package com.example.hotel;

import java.time.Instant;
import java.time.LocalDate;

/** Events the outbox records, in the same transaction as the change they describe. */
public sealed interface ReservationEvent {
    String reservationId();

    record ReservationHeld(String reservationId, long hotelId, String roomType, LocalDate checkIn,
                           LocalDate checkOut, int rooms, Instant holdExpiresAt) implements ReservationEvent {
        public static ReservationHeld of(Hold h) {
            return new ReservationHeld(h.reservationId(), h.hotelId(), h.roomType(), h.checkIn(), h.checkOut(),
                    h.rooms(), h.holdExpiresAt());
        }
    }

    record ReservationConfirmed(String reservationId, String confirmationCode, String paymentId)
            implements ReservationEvent {
    }

    /** Rooms went back on sale: the hold expired, or a payment was abandoned and cancelled at the provider. */
    record ReservationReleased(String reservationId, String reason) implements ReservationEvent {
    }

    record ReservationCancelled(String reservationId) implements ReservationEvent {
    }
}
