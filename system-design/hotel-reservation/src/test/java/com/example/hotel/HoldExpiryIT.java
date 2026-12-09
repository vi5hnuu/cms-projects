package com.example.hotel;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import org.junit.jupiter.api.Test;

/** Article 332: holds are locks with an expiry; expiry and confirm are compare-and-set on the status. */
class HoldExpiryIT extends IntegrationTest {

    @Test
    void expiredHoldsGiveTheirRoomsBackExactlyOnce() throws Exception {
        long hotel = newHotel(MAR_13, MAR_15, 10, 1, 5);
        List<Hold> holds = List.of(hold(hotel, MAR_13, MAR_15), hold(hotel, MAR_13, MAR_15), hold(hotel, MAR_13, MAR_15));
        assertThat(reserved(hotel, MAR_13)).isEqualTo(8);

        clock.advance(Duration.ofMinutes(15).minusSeconds(1));
        assertThat(reservations.releaseExpired(clock.instant(), 100)).isZero();   // not yet

        clock.advance(Duration.ofSeconds(1));
        List<Callable<Integer>> twoJobInstances = List.of(
                () -> reservations.releaseExpired(clock.instant(), 100),
                () -> reservations.releaseExpired(clock.instant(), 100));
        List<Result<Integer>> released = concurrently(twoJobInstances);

        assertThat(released).allMatch(Result::ok);
        // Other tests' holds may expire in the same run; ours are released once, whichever job got them.
        assertThat(released.stream().mapToInt(Result::value).sum()).isGreaterThanOrEqualTo(3);
        assertThat(reserved(hotel, MAR_13)).isEqualTo(5);
        assertThat(reserved(hotel, MAR_14)).isEqualTo(5);
        for (Hold h : holds) {
            assertThat(status(h.reservationId())).isEqualTo("released");
            assertThat(outboxEvents(h.reservationId(), "ReservationReleased")).isEqualTo(1);
        }
    }

    @Test
    void confirmRacingTheExpiryJobExactlyOneWinsForEveryHold() throws Exception {
        long hotel = newHotel(MAR_13, MAR_14, 100, 10, 0);
        List<Hold> holds = new ArrayList<>();
        for (int i = 0; i < 40; i++) holds.add(hold(hotel, MAR_13, MAR_14));
        Instant expiry = holds.getFirst().holdExpiresAt();

        // The guests press "pay" one second before the hold ends (3-D Secure keeps them confirming);
        // the expiry job, on another node whose clock is two seconds ahead, runs at the same moment.
        clock.set(expiry.minusSeconds(1));
        List<Callable<Object>> racers = new ArrayList<>();
        for (Hold h : holds) {
            racers.add(() -> confirm.confirm("customer:1", newKey(), h.reservationId(), "tok_3ds"));
            racers.add(() -> reservations.releaseExpired(expiry.plusSeconds(1), 1));   // many small job runs
        }
        List<Result<Object>> results = concurrently(racers);

        long confirming = holds.stream().filter(h -> status(h.reservationId()).equals("confirming")).count();
        long released = holds.stream().filter(h -> status(h.reservationId()).equals("released")).count();
        assertThat(confirming + released).isEqualTo(40);                        // each hold: one winner
        assertThat(reserved(hotel, MAR_13)).isEqualTo((int) confirming);       // and the counter agrees
        List<Throwable> refused = results.stream().filter(r -> !r.ok()).map(Result::error).toList();
        assertThat(refused).hasSize((int) released)                              // each loser of the race was told
                .allMatch(e -> e instanceof ApiException api && api.type().equals("hold-expired"));
    }

    @Test
    void confirmAfterTheHoldEndedIsRefusedAndTheJobReleasesIt() {
        long hotel = newHotel(MAR_13, MAR_14, 10, 1, 0);
        Hold h = hold(hotel, MAR_13, MAR_14);

        clock.advance(Duration.ofMinutes(15).plusSeconds(10));             // expired, but the job hasn't run yet
        assertThatThrownBy(() -> confirm.confirm("customer:1", newKey(), h.reservationId(), "tok_ok"))
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.type()).isEqualTo("hold-expired"));
        assertThat(db.sql("SELECT count(*) FROM payment_attempt WHERE reservation_id = ?").param(h.reservationId())
                .query(Integer.class).single()).isZero();                    // the attempt rolled back with it

        reservations.releaseExpired(clock.instant(), 100);
        assertThat(status(h.reservationId())).isEqualTo("released");
        assertThat(reserved(hotel, MAR_13)).isZero();
    }
}
