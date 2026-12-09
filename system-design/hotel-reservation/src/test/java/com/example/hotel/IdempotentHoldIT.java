package com.example.hotel;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import org.junit.jupiter.api.Test;

/** Article 332: an Idempotency-Key turns a double click (or a retry after a timeout) into one hold. */
class IdempotentHoldIT extends IntegrationTest {

    @Test
    void theSameKeySentTwentyTimesAtOnceMakesOneReservation() throws Exception {
        long hotel = newHotel(MAR_13, MAR_14, 10, 1, 0);
        String key = newKey();
        List<Callable<Hold>> clicks = new ArrayList<>();
        for (int i = 0; i < 20; i++) clicks.add(() -> booking.hold("customer:1", key, stay(hotel, MAR_13, MAR_14)));

        List<Result<Hold>> results = concurrently(clicks);

        assertThat(results).allMatch(Result::ok);
        assertThat(results.stream().map(Result::value).distinct()).hasSize(1);   // identical answers
        String id = results.getFirst().value().reservationId();
        assertThat(reserved(hotel, MAR_13)).isEqualTo(1);
        assertThat(outboxEvents(id, "ReservationHeld")).isEqualTo(1);
    }

    @Test
    void theSameKeyWithADifferentRequestIsRefused() {
        long hotel = newHotel(MAR_13, MAR_14, 10, 1, 0);
        String key = newKey();
        booking.hold("customer:1", key, stay(hotel, MAR_13, MAR_14));

        HoldRequest twoRooms = new HoldRequest(hotel, "STD-QUEEN", MAR_13, MAR_14, 2);
        assertThatThrownBy(() -> booking.hold("customer:1", key, twoRooms)).isInstanceOf(KeyReuseException.class);
        assertThat(reserved(hotel, MAR_13)).isEqualTo(1);
    }

    @Test
    void keysAreScopedPerCustomer() {
        long hotel = newHotel(MAR_13, MAR_14, 10, 1, 0);
        String key = newKey();
        Hold a = booking.hold("customer:1", key, stay(hotel, MAR_13, MAR_14));
        Hold b = booking.hold("customer:2", key, stay(hotel, MAR_13, MAR_14));

        assertThat(a.reservationId()).isNotEqualTo(b.reservationId());   // one account can't replay another's
        assertThat(reserved(hotel, MAR_13)).isEqualTo(2);
    }
}
