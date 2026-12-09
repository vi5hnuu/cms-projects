package com.example.payments;

import static com.example.payments.PaymentStatus.*;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.EnumSet;
import org.junit.jupiter.api.Test;

/** Article 344's state machine rules. */
class PaymentStatusTest {
    @Test
    void finalStatesAreNeverLeft() {
        for (PaymentStatus next : PaymentStatus.values()) {
            assertThat(next.allowedFrom()).doesNotContain(SUCCEEDED, CANCELED);
        }
    }

    @Test
    void succeededIsAcceptedFromEveryOpenState() {
        assertThat(SUCCEEDED.allowedFrom()).isEqualTo(EnumSet.complementOf(EnumSet.of(SUCCEEDED, CANCELED)));
    }

    @Test
    void aDeclineGoesBackToRequiresPaymentMethod() {
        assertThat(REQUIRES_PAYMENT_METHOD.allowedFrom()).contains(PROCESSING, REQUIRES_ACTION);
    }
}
