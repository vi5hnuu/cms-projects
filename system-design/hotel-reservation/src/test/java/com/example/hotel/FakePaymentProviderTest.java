package com.example.hotel;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.hotel.PaymentOutcome.Status;
import java.time.Duration;
import org.junit.jupiter.api.Test;

/** The fake behaves like a real provider where the design depends on it: idempotent keys, unknown is not declined. */
class FakePaymentProviderTest {
    final FakePaymentProvider provider = new FakePaymentProvider();
    static final Duration T = Duration.ofSeconds(1);

    @Test
    void aRepeatedKeyReturnsTheSamePaymentAndChargesOnce() {
        PaymentOutcome first = provider.pay("rsv_A:confirm", 20000, "tok_ok", T);
        PaymentOutcome again = provider.pay("rsv_A:confirm", 20000, "tok_ok", T);
        assertThat(first.status()).isEqualTo(Status.APPROVED);
        assertThat(again).isEqualTo(first);
        assertThat(provider.charges("rsv_A:confirm")).isEqualTo(1);
    }

    @Test
    void afterADeclineTheSamePaymentMayBeTriedWithAnotherCard() {
        assertThat(provider.pay("rsv_B:confirm", 20000, "tok_decline", T).status()).isEqualTo(Status.DECLINED);
        assertThat(provider.pay("rsv_B:confirm", 20000, "tok_ok", T).status()).isEqualTo(Status.APPROVED);
    }

    @Test
    void aTimeoutIsUnknownAndCancellingAPendingPaymentTakesNothing() {
        assertThat(provider.pay("rsv_C:confirm", 20000, "tok_slow", Duration.ofMillis(100)).status())
                .isEqualTo(Status.UNKNOWN);
        assertThat(provider.lookup("rsv_C:confirm").status()).isEqualTo(Status.PENDING);
        assertThat(provider.cancel("rsv_C:confirm").status()).isEqualTo(Status.DECLINED);
        assertThat(provider.lookup("rsv_unknown:confirm").status()).isEqualTo(Status.UNKNOWN);

        assertThat(provider.pay("rsv_D:confirm", 20000, "tok_3ds", T).status()).isEqualTo(Status.PENDING);
        assertThat(provider.cancel("rsv_D:confirm").status()).isEqualTo(Status.DECLINED);
        assertThat(provider.charges("rsv_D:confirm")).isZero();
    }
}
