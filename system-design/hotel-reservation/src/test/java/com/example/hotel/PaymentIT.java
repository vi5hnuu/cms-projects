package com.example.hotel;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.example.hotel.ConfirmResult.Outcome;
import com.example.hotel.PaymentOutcome.Status;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/** Article 333: confirm with an external payment provider; never release rooms while money might be taken. */
class PaymentIT extends IntegrationTest {
    @Autowired PaymentAttempts attempts;

    @Test
    void anApprovedPaymentConfirmsAndARepeatedKeyIsNotChargedTwice() {
        long hotel = newHotel(MAR_13, MAR_15, 10, 1, 0);
        Hold h = hold(hotel, MAR_13, MAR_15);
        String key = newKey();

        ConfirmResult first = confirm.confirm("customer:1", key, h.reservationId(), "tok_ok");
        ConfirmResult again = confirm.confirm("customer:1", key, h.reservationId(), "tok_ok");

        assertThat(first.outcome()).isEqualTo(Outcome.CONFIRMED);
        assertThat(first.confirmationCode()).startsWith(hotel + "-");
        assertThat(again).isEqualTo(first);                                   // the stored answer
        assertThat(provider.charges(h.reservationId() + ":confirm")).isEqualTo(1);
        assertThat(status(h.reservationId())).isEqualTo("confirmed");
        assertThat(outboxEvents(h.reservationId(), "ReservationConfirmed")).isEqualTo(1);
        assertThat(reserved(hotel, MAR_13)).isEqualTo(1);
    }

    @Test
    void aDeclineKeepsTheHoldAndAnotherCardCanStillConfirm() {
        long hotel = newHotel(MAR_13, MAR_14, 10, 1, 0);
        Hold h = hold(hotel, MAR_13, MAR_14);

        ConfirmResult declined = confirm.confirm("customer:1", newKey(), h.reservationId(), "tok_decline");
        assertThat(declined.outcome()).isEqualTo(Outcome.DECLINED);
        Reservation r = reservations.find(h.reservationId()).orElseThrow();
        assertThat(r.status()).isEqualTo("held");
        assertThat(r.holdExpiresAt()).isEqualTo(h.holdExpiresAt());          // the original expiry, not extended
        assertThat(reserved(hotel, MAR_13)).isEqualTo(1);

        clock.advance(Duration.ofMinutes(2));
        ConfirmResult approved = confirm.confirm("customer:1", newKey(), h.reservationId(), "tok_ok");
        assertThat(approved.outcome()).isEqualTo(Outcome.CONFIRMED);
    }

    @Test
    void aProviderTimeoutLeavesTheBookingConfirmingUntilTheReconcilerLearnsItWasPaid() {
        long hotel = newHotel(MAR_13, MAR_14, 10, 1, 0);
        Hold h = hold(hotel, MAR_13, MAR_14);
        String providerKey = h.reservationId() + ":confirm";

        ConfirmResult timedOut = confirm.confirm("customer:1", newKey(), h.reservationId(), "tok_slow");   // 4 s
        assertThat(timedOut.outcome()).isEqualTo(Outcome.CONFIRMING);          // 202, not a decline

        clock.advance(Duration.ofMinutes(20));                                 // far past the hold's 15 minutes
        reservations.releaseExpired(clock.instant(), 100);
        assertThat(status(h.reservationId())).isEqualTo("confirming");        // confirming never expires
        assertThat(reserved(hotel, MAR_13)).isEqualTo(1);

        await().atMost(Duration.ofSeconds(10))
                .until(() -> provider.lookup(providerKey).status() == Status.APPROVED);   // the bank answers late
        reconciler.run();

        assertThat(status(h.reservationId())).isEqualTo("confirmed");
        assertThat(reserved(hotel, MAR_13)).isEqualTo(1);                      // the room was never given away
        assertThat(provider.charges(providerKey)).isEqualTo(1);
    }

    @Test
    void theSameOutcomeDeliveredManyTimesIsAppliedOnce() throws Exception {
        long hotel = newHotel(MAR_13, MAR_14, 10, 1, 0);
        Hold h = hold(hotel, MAR_13, MAR_14);
        confirm.confirm("customer:1", newKey(), h.reservationId(), "tok_3ds");
        Attempt a = attempts.unsettled(clock.instant(), 1000).stream()
                .filter(x -> x.reservationId().equals(h.reservationId())).findFirst().orElseThrow();

        // The reconciler, a retry and duplicated provider callbacks all report the same approval at once.
        List<Callable<ConfirmResult>> deliveries = new ArrayList<>();
        for (int i = 0; i < 10; i++) deliveries.add(() -> confirm.settle(a, PaymentOutcome.approved("pay_1")));
        List<Result<ConfirmResult>> results = concurrently(deliveries);

        assertThat(results).allMatch(r -> r.ok() && r.value().outcome() == Outcome.CONFIRMED);
        assertThat(results.stream().map(r -> r.value().confirmationCode()).distinct()).hasSize(1);
        assertThat(outboxEvents(h.reservationId(), "ReservationConfirmed")).isEqualTo(1);
    }

    @Test
    void anAbandonedPaymentIsCancelledAtTheProviderBeforeTheRoomsGoBack() {
        long hotel = newHotel(MAR_13, MAR_14, 10, 1, 0);
        Hold h = hold(hotel, MAR_13, MAR_14);
        String key = newKey();
        assertThat(confirm.confirm("customer:1", key, h.reservationId(), "tok_3ds").outcome())
                .isEqualTo(Outcome.CONFIRMING);                                 // guest leaves the 3-D Secure page

        clock.advance(Duration.ofMinutes(20));
        reservations.releaseExpired(clock.instant(), 100);
        reconciler.run();                                                      // provider: still pending
        assertThat(status(h.reservationId())).isEqualTo("confirming");
        assertThat(reserved(hotel, MAR_13)).isEqualTo(1);

        clock.advance(Duration.ofMinutes(10).plusSeconds(1));                  // past the 30-minute deadline
        reconciler.run();

        assertThat(provider.lookup(h.reservationId() + ":confirm").status()).isEqualTo(Status.DECLINED);
        assertThat(status(h.reservationId())).isEqualTo("released");
        assertThat(reserved(hotel, MAR_13)).isZero();
        assertThat(outboxEvents(h.reservationId(), "ReservationReleased")).isEqualTo(1);
        assertThat(confirm.confirm("customer:1", key, h.reservationId(), "tok_3ds").outcome())
                .isEqualTo(Outcome.HOLD_EXPIRED);                               // the repeated key's answer
    }

    @Test
    void moneyTakenJustBeforeTheDeadlineConfirmsInsteadOfReleasing() {
        long hotel = newHotel(MAR_13, MAR_14, 10, 1, 0);
        Hold h = hold(hotel, MAR_13, MAR_14);
        String providerKey = h.reservationId() + ":confirm";
        confirm.confirm("customer:1", newKey(), h.reservationId(), "tok_slow");
        await().atMost(Duration.ofSeconds(10)).until(() -> provider.lookup(providerKey).status() == Status.APPROVED);

        clock.advance(Duration.ofMinutes(31));                                 // the reconciler first looks now
        reconciler.run();                                                      // cancel fails: already paid

        assertThat(status(h.reservationId())).isEqualTo("confirmed");          // forward recovery
        assertThat(reserved(hotel, MAR_13)).isEqualTo(1);
    }
}
