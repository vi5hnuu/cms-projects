package com.example.hotel;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import org.junit.jupiter.api.Test;

/** Article 331: :cancel gives the rooms back once, and repeating it returns the same answer. */
class CancelIT extends IntegrationTest {

    @Test
    void cancellingTenTimesAtOnceGivesTheRoomsBackOnce() throws Exception {
        long hotel = newHotel(MAR_13, MAR_15, 10, 1, 4);
        Hold h = hold(hotel, MAR_13, MAR_15);
        confirm.confirm("customer:1", newKey(), h.reservationId(), "tok_ok");
        assertThat(reserved(hotel, MAR_14)).isEqualTo(5);

        List<Callable<Reservation>> cancels = new ArrayList<>();
        for (int i = 0; i < 10; i++) cancels.add(() -> reservations.cancel(h.reservationId()));
        List<Result<Reservation>> results = concurrently(cancels);

        assertThat(results).allMatch(r -> r.ok() && r.value().status().equals("cancelled"));
        assertThat(reserved(hotel, MAR_13)).isEqualTo(4);
        assertThat(reserved(hotel, MAR_14)).isEqualTo(4);
        assertThat(outboxEvents(h.reservationId(), "ReservationCancelled")).isEqualTo(1);
    }
}
