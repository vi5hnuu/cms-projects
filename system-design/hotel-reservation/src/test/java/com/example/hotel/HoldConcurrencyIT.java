package com.example.hotel;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import org.junit.jupiter.api.Test;

/** Article 332: no overbooking under concurrent holds, and multi-night stays are all-or-nothing. */
class HoldConcurrencyIT extends IntegrationTest {

    @Test
    void twoHundredConcurrentHoldsOnFiveRoomsLeftExactlyFiveSucceed() throws Exception {
        long hotel = newHotel(MAR_13, MAR_14, 120, 5, 120);            // limit 125, 5 left
        List<Callable<Hold>> guests = new ArrayList<>();
        for (int i = 0; i < 200; i++) guests.add(() -> hold(hotel, MAR_13, MAR_14));

        List<Result<Hold>> results = concurrently(guests);

        assertThat(results.stream().filter(Result::ok)).hasSize(5);
        assertThat(results.stream().filter(r -> !r.ok()).map(Result::error))
                .hasSize(195).allMatch(e -> e instanceof SoldOutException);
        assertThat(reserved(hotel, MAR_13)).isEqualTo(125);
        assertThat(heldRooms(hotel, MAR_13)).isEqualTo(5);
    }

    @Test
    void overlappingMultiNightStaysNeitherDeadlockNorOversell() throws Exception {
        long hotel = newHotel(MAR_12, MAR_16, 20, 2, 0);              // limit 22 on 12, 13, 14, 15
        List<Callable<Hold>> guests = new ArrayList<>();
        for (int i = 0; i < 100; i++) {
            boolean early = i % 2 == 0;                                // 12-15 and 13-16 share the 13th and 14th
            guests.add(() -> hold(hotel, early ? MAR_12 : MAR_13, early ? MAR_15 : MAR_16));
        }

        List<Result<Hold>> results = concurrently(guests);

        // Every failure is a clean sold-out: no deadlock (40P01), no constraint error leaking out.
        assertThat(results.stream().filter(r -> !r.ok()).map(Result::error)).allMatch(e -> e instanceof SoldOutException);
        assertThat(results.stream().filter(Result::ok)).hasSize(22);  // every stay needs the 13th and 14th
        for (LocalDate night = MAR_12; night.isBefore(MAR_16); night = night.plusDays(1)) {
            assertThat(reserved(hotel, night)).isLessThanOrEqualTo(22)
                    .isEqualTo(heldRooms(hotel, night));                // counters agree with the reservations
        }
    }

    @Test
    void aStayWithOneFullNightTakesNothingAndCanBeRetriedWithTheSameKey() {
        long hotel = newHotel(MAR_12, MAR_15, 120, 5, 0);
        setReserved(hotel, MAR_12, 118);
        setReserved(hotel, MAR_13, 125);                               // the concert night is full
        setReserved(hotel, MAR_14, 101);
        String key = newKey();

        assertThatThrownBy(() -> booking.hold("customer:1", key, stay(hotel, MAR_12, MAR_15)))
                .isInstanceOf(SoldOutException.class);
        assertThat(List.of(reserved(hotel, MAR_12), reserved(hotel, MAR_13), reserved(hotel, MAR_14)))
                .containsExactly(118, 125, 101);                       // the 12th and 14th were rolled back
        assertThat(reservationCount(hotel)).isZero();
        assertThat(db.sql("SELECT count(*) FROM idempotency_key WHERE key = ?").param(key)
                .query(Integer.class).single()).isZero();             // the failure didn't keep the key

        setReserved(hotel, MAR_13, 124);                               // someone cancels
        Hold hold = booking.hold("customer:1", key, stay(hotel, MAR_12, MAR_15));   // the guest retries
        assertThat(hold.totalMinor()).isEqualTo(30000);
        assertThat(List.of(reserved(hotel, MAR_12), reserved(hotel, MAR_13), reserved(hotel, MAR_14)))
                .containsExactly(119, 125, 102);
        assertThat(outboxEvents(hold.reservationId(), "ReservationHeld")).isEqualTo(1);
    }

    @Test
    void aStoppedOrMissingNightIsNotForSale() {
        long hotel = newHotel(MAR_12, MAR_15, 10, 1, 0);               // no row for the 15th
        db.sql("UPDATE inventory SET stop_sell = true WHERE hotel_id = ? AND night = ?").params(hotel, MAR_13).update();

        assertThatThrownBy(() -> hold(hotel, MAR_12, MAR_14)).isInstanceOf(SoldOutException.class);
        assertThatThrownBy(() -> hold(hotel, MAR_14, MAR_16)).isInstanceOf(SoldOutException.class);
        assertThat(List.of(reserved(hotel, MAR_12), reserved(hotel, MAR_13), reserved(hotel, MAR_14)))
                .containsExactly(0, 0, 0);
        assertThat(reservationCount(hotel)).isZero();
    }

    private int heldRooms(long hotel, LocalDate night) {
        return db.sql("""
                SELECT coalesce(sum(rooms), 0) FROM reservation
                 WHERE hotel_id = ? AND status = 'held' AND check_in <= ? AND check_out > ?""")
                .params(hotel, night, night).query(Integer.class).single();
    }

    private int reservationCount(long hotel) {
        return db.sql("SELECT count(*) FROM reservation WHERE hotel_id = ?").param(hotel).query(Integer.class).single();
    }
}
