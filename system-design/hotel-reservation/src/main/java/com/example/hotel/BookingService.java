package com.example.hotel;

import com.example.hotel.ReservationEvent.ReservationHeld;
import java.time.Clock;
import java.time.Duration;
import java.util.Optional;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** The hold of article 332: one short transaction at read committed. */
@Service
public class BookingService {
    public static final Duration HOLD_TTL = Duration.ofMinutes(15);

    private final IdempotencyKeys keys;
    private final Inventory inventory;
    private final Reservations reservations;
    private final Outbox outbox;
    private final Clock clock;

    public BookingService(IdempotencyKeys keys, Inventory inventory, Reservations reservations, Outbox outbox,
                          Clock clock) {
        this.keys = keys;
        this.inventory = inventory;
        this.reservations = reservations;
        this.outbox = outbox;
        this.clock = clock;
    }

    @Transactional
    public Hold hold(String scope, String key, HoldRequest r) {
        Optional<Hold> earlier = keys.claim(scope, key, r.fingerprint());   // waits on a concurrent twin
        if (earlier.isPresent()) return earlier.get();                       // same key: same answer
        int nights = inventory.reserve(r.hotelId(), r.roomType(), r.checkIn(), r.checkOut(), r.rooms());
        if (nights != r.nights()) throw new SoldOutException(r);            // rolls back key and counters
        Hold hold = reservations.insertHeld(r, clock.instant().plus(HOLD_TTL));
        keys.complete(scope, key, hold);
        outbox.append(ReservationHeld.of(hold));
        return hold;
    }
}
