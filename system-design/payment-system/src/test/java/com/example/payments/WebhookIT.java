package com.example.payments;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** Article 344: signed, de-duplicated webhooks applied through a forward-only state machine. */
class WebhookIT extends IntegrationTest {

    @Test
    void aCaptureDeliveredTwiceIsAppliedOnceWithBalancedPostings() {
        // The fake PSP sends "processing" then "succeeded", each twice (fake-psp.webhook-copies: 2).
        String paymentId = pay("tok_visa", 42000, 6500);

        assertThat(status(paymentId)).isEqualTo(PaymentStatus.SUCCEEDED);
        assertThat(entries(paymentId)).containsExactly(          // article 344's figure, in cents
                "capture psp_balance 48500",
                "capture seller:118:pending -37800",
                "capture seller:131:pending -5850",
                "capture commission -4850",
                "psp_fee psp_fees 704",
                "psp_fee psp_balance -704");
        assertThat(count("SELECT count(*) FROM outbox WHERE msg_key = ?", paymentId)).isEqualTo(2);   // processing, succeeded
        assertThat(nonZeroCurrencyTotals()).isEmpty();
    }

    @Test
    void aTamperedBodyOrAnOldTimestampIs400AndChangesNothing() {
        String paymentId = pay("tok_lost_webhook", 48500);       // left in processing
        long now = clock.instant().getEpochSecond();

        assertThat(deliver("msg_tamper", paymentId, "succeeded", now, currentSecret, true)).isEqualTo(400);
        assertThat(deliver("msg_replay", paymentId, "succeeded", now - 1200, currentSecret, false)).isEqualTo(400);
        assertThat(deliver("msg_forged", paymentId, "succeeded", now, "whsec_" + "Zm9yZ2Vk", false)).isEqualTo(400);

        assertThat(status(paymentId)).isEqualTo(PaymentStatus.PROCESSING);
        assertThat(entries(paymentId)).isEmpty();
        assertThat(count("SELECT count(*) FROM psp_event WHERE event_id IN ('msg_tamper', 'msg_replay', 'msg_forged')"))
                .isZero();
    }

    @Test
    void theOldSecretIsAcceptedDuringARotation() {
        String paymentId = pay("tok_lost_webhook", 6500);

        int code = deliver("msg_" + newKey(), paymentId, "succeeded", clock.instant().getEpochSecond(),
                previousSecret, false);

        assertThat(code).isEqualTo(200);
        assertThat(status(paymentId)).isEqualTo(PaymentStatus.SUCCEEDED);
    }

    @Test
    void aLateProcessingEventAfterSuccessIsRecordedButChangesNothing() {
        String paymentId = pay("tok_visa", 6500);
        String late = "msg_" + newKey();

        assertThat(deliver(late, paymentId, "processing")).isEqualTo(200);

        assertThat(status(paymentId)).isEqualTo(PaymentStatus.SUCCEEDED);   // final states are final
        assertThat(count("SELECT count(*) FROM psp_event WHERE event_id = ?", late)).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM ledger_txn WHERE ref = ?", paymentId)).isEqualTo(2);
    }

    @Test
    void successIsAcceptedEvenWhenTheProcessingEventNeverArrived() {
        String paymentId = createPayment(newKey(), newCheckout(6500)).text("payment_id");   // requires_payment_method

        assertThat(deliver("msg_" + newKey(), paymentId, "succeeded")).isEqualTo(200);

        assertThat(status(paymentId)).isEqualTo(PaymentStatus.SUCCEEDED);
        assertThat(count("SELECT count(*) FROM ledger_txn WHERE ref = ? AND kind = 'capture'", paymentId)).isEqualTo(1);
    }

    @Test
    void aRedeliveredOldEventCannotUndoALaterOne() {
        // processing (m1), then a decline (m2), then m1 again. requires_payment_method -> processing is a
        // legal step, so only the inbox stops the old message from reopening the declined attempt.
        String paymentId = createPayment(newKey(), newCheckout(6500)).text("payment_id");
        String m1 = "msg_" + newKey();
        deliver(m1, paymentId, "processing");
        deliver("msg_" + newKey(), paymentId, "requires_payment_method");

        assertThat(deliver(m1, paymentId, "processing")).isEqualTo(200);

        assertThat(status(paymentId)).isEqualTo(PaymentStatus.REQUIRES_PAYMENT_METHOD);
        assertThat(count("SELECT count(*) FROM outbox WHERE msg_key = ?", paymentId)).isEqualTo(2);
    }

    @Test
    void aDeclineSendsTheBuyerBackForAnotherCardAndMovesNoMoney() {
        String paymentId = pay("tok_decline", 6500);

        assertThat(status(paymentId)).isEqualTo(PaymentStatus.REQUIRES_PAYMENT_METHOD);
        assertThat(entries(paymentId)).isEmpty();
    }
}
