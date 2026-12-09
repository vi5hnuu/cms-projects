package com.example.hotel;

import com.example.hotel.Inventory.Stay;
import com.example.hotel.ReservationEvent.ReservationCancelled;
import com.example.hotel.ReservationEvent.ReservationConfirmed;
import com.example.hotel.ReservationEvent.ReservationReleased;
import java.security.SecureRandom;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/**
 * Reservation rows and their state machine (article 331): held -> confirming -> confirmed, confirming -> held
 * on a decline, held -> released on expiry, confirming -> released after a cancelled payment, confirmed ->
 * cancelled. Every transition is a compare-and-set on the current status, and every transition that gives
 * rooms back changes the counters in the same transaction.
 */
@Repository
public class Reservations {
    private static final String COLUMNS = """
            reservation_id, status, hotel_id, room_type, check_in, check_out, rooms, total_minor, currency,
            hold_expires_at, confirmation_code""";

    private final JdbcClient db;
    private final Inventory inventory;
    private final Outbox outbox;
    private final Clock clock;
    private final SecureRandom random = new SecureRandom();

    public Reservations(JdbcClient db, Inventory inventory, Outbox outbox, Clock clock) {
        this.db = db;
        this.inventory = inventory;
        this.outbox = outbox;
        this.clock = clock;
    }

    /** Inserts the reservation as held, priced from the nightly rates. Runs inside the hold's transaction. */
    public Hold insertHeld(HoldRequest r, Instant expiresAt) {
        Instant holdExpiresAt = expiresAt.truncatedTo(ChronoUnit.SECONDS);   // the answer a repeat gets back too
        String id = "rsv_" + randomCode(10);
        OffsetDateTime now = utc(clock.instant());
        record Price(long total, String currency) { }
        Price price = db.sql("""
                SELECT sum(amount_minor) * :rooms AS total, min(currency) AS currency FROM nightly_rate
                 WHERE hotel_id = :hotel AND room_type = :type AND night >= :in AND night < :out
                HAVING count(*) = :nights""")
                .param("rooms", r.rooms()).param("hotel", r.hotelId()).param("type", r.roomType())
                .param("in", r.checkIn()).param("out", r.checkOut()).param("nights", r.nights())
                .query(Price.class).optional()
                .orElseThrow(() -> new IllegalStateException("no price for every night of " + r));
        db.sql("""
                INSERT INTO reservation (reservation_id, hotel_id, room_type, check_in, check_out, rooms, status,
                                         total_minor, currency, hold_expires_at, created_at, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, 'held', ?, ?, ?, ?, ?)""")
                .params(id, r.hotelId(), r.roomType(), r.checkIn(), r.checkOut(), r.rooms(),
                        price.total(), price.currency(), utc(holdExpiresAt), now, now)
                .update();
        return new Hold(id, r.hotelId(), r.roomType(), r.checkIn(), r.checkOut(), r.rooms(), holdExpiresAt,
                price.total(), price.currency());
    }

    /** The hold as first answered (a repeated hold key gets this, whatever the status is now). */
    public Hold findHold(String reservationId) {
        Reservation r = find(reservationId).orElseThrow();
        return new Hold(r.reservationId(), r.hotelId(), r.roomType(), r.checkIn(), r.checkOut(), r.rooms(),
                r.holdExpiresAt(), r.totalMinor(), r.currency());
    }

    public Optional<Reservation> find(String reservationId) {
        return db.sql("SELECT " + COLUMNS + " FROM reservation WHERE reservation_id = ?")
                .param(reservationId).query(Reservations::reservation).optional();
    }

    /**
     * The expiry job's step: releases up to {@code batch} holds whose time has passed, in one transaction.
     * Only status held is touched, so a reservation that moved to confirming a moment earlier stays; SKIP
     * LOCKED lets several job instances (or a confirm holding the row) pass each other without waiting.
     */
    @Transactional
    public int releaseExpired(Instant now, int batch) {
        List<Released> released = db.sql("""
                UPDATE reservation SET status = 'released', updated_at = :now
                 WHERE status = 'held' AND reservation_id IN (
                       SELECT reservation_id FROM reservation
                        WHERE status = 'held' AND hold_expires_at <= :now
                        ORDER BY hold_expires_at LIMIT :batch
                          FOR UPDATE SKIP LOCKED)
                RETURNING reservation_id, hotel_id, room_type, check_in, check_out, rooms""")
                .param("now", utc(now)).param("batch", batch)
                .query(Released.class).list();
        inventory.release(released.stream().map(Released::stay).toList());
        released.forEach(r -> outbox.append(new ReservationReleased(r.reservationId(), "hold-expired")));
        return released.size();
    }

    /** Approved payment: confirming -> confirmed, attempt approved, ReservationConfirmed, in one transaction. */
    @Transactional
    public ConfirmResult markConfirmed(Attempt a, PaymentOutcome out) {
        String code = find(a.reservationId()).orElseThrow().hotelId() + "-" + randomCode(5);
        int moved = db.sql("""
                UPDATE reservation SET status = 'confirmed', confirmation_code = ?, updated_at = ?
                 WHERE reservation_id = ? AND status = 'confirming'""")
                .params(code, utc(clock.instant()), a.reservationId()).update();
        if (moved == 0) return ConfirmResult.current(find(a.reservationId()).orElseThrow());   // settled already
        setAttemptState(a, "approved", out.paymentId());
        outbox.append(new ReservationConfirmed(a.reservationId(), code, out.paymentId()));
        return new ConfirmResult(a.reservationId(), ConfirmResult.Outcome.CONFIRMED, code);
    }

    /** Declined payment: confirming -> held with its original expiry, so the guest can try another card. */
    @Transactional
    public ConfirmResult backToHeld(Attempt a, PaymentOutcome out) {
        int moved = db.sql("""
                UPDATE reservation SET status = 'held', updated_at = ?
                 WHERE reservation_id = ? AND status = 'confirming'""")
                .params(utc(clock.instant()), a.reservationId()).update();
        if (moved == 0) return ConfirmResult.current(find(a.reservationId()).orElseThrow());
        setAttemptState(a, "declined", null);
        return new ConfirmResult(a.reservationId(), ConfirmResult.Outcome.DECLINED, null);
    }

    /**
     * The payment deadline passed and the provider confirmed it took nothing: confirming -> released and the
     * rooms go back. Only ever called after a successful cancel at the provider.
     */
    @Transactional
    public boolean releaseAbandoned(Attempt a) {
        Optional<Released> released = db.sql("""
                UPDATE reservation SET status = 'released', updated_at = ?
                 WHERE reservation_id = ? AND status = 'confirming'
                RETURNING reservation_id, hotel_id, room_type, check_in, check_out, rooms""")
                .params(utc(clock.instant()), a.reservationId()).query(Released.class).optional();
        if (released.isEmpty()) return false;
        inventory.release(List.of(released.get().stay()));
        setAttemptState(a, "cancelled", null);
        outbox.append(new ReservationReleased(a.reservationId(), "payment-abandoned"));
        return true;
    }

    /** :cancel. confirmed -> cancelled and the rooms go back; repeating it returns the same answer. */
    @Transactional
    public Reservation cancel(String reservationId) {
        Optional<Released> cancelled = db.sql("""
                UPDATE reservation SET status = 'cancelled', updated_at = ?
                 WHERE reservation_id = ? AND status = 'confirmed'
                RETURNING reservation_id, hotel_id, room_type, check_in, check_out, rooms""")
                .params(utc(clock.instant()), reservationId).query(Released.class).optional();
        if (cancelled.isPresent()) {
            inventory.release(List.of(cancelled.get().stay()));
            outbox.append(new ReservationCancelled(reservationId));   // a payment service would refund from this
        }
        Reservation now = find(reservationId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "not-found", "No reservation " + reservationId));
        if (!now.status().equals("cancelled"))
            throw new ApiException(HttpStatus.CONFLICT, "not-cancellable", "Reservation is " + now.status());
        return now;
    }

    private void setAttemptState(Attempt a, String state, String paymentId) {
        db.sql("UPDATE payment_attempt SET state = ?, payment_id = ? WHERE attempt_id = ? AND state = 'sent'")
                .params(state, paymentId, a.attemptId()).update();
    }

    private record Released(String reservationId, long hotelId, String roomType, LocalDate checkIn,
                            LocalDate checkOut, int rooms) {
        Stay stay() {
            return new Stay(hotelId, roomType, checkIn, checkOut, rooms);
        }
    }

    private static Reservation reservation(ResultSet rs, int row) throws SQLException {
        return new Reservation(rs.getString("reservation_id"), rs.getString("status"), rs.getLong("hotel_id"),
                rs.getString("room_type"), rs.getObject("check_in", LocalDate.class),
                rs.getObject("check_out", LocalDate.class), rs.getInt("rooms"), rs.getLong("total_minor"),
                rs.getString("currency"), rs.getObject("hold_expires_at", OffsetDateTime.class).toInstant(),
                rs.getString("confirmation_code"));
    }

    static OffsetDateTime utc(Instant i) {
        return i.atOffset(ZoneOffset.UTC);
    }

    private static final char[] CROCKFORD = "0123456789ABCDEFGHJKMNPQRSTVWXYZ".toCharArray();

    private String randomCode(int length) {
        char[] c = new char[length];
        for (int i = 0; i < length; i++) c[i] = CROCKFORD[random.nextInt(CROCKFORD.length)];
        return new String(c);
    }
}
