package com.example.payments;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Article 345: the daily reconciliation against the PSP's settlement report. One mismatch of each kind
 * is injected on a day; the run must put each in its bin, fix the mechanical ones, and be safe to re-run.
 */
class ReconciliationIT extends IntegrationTest {
    @Autowired Reconciliation reconciliation;
    @Autowired TransactionTemplate tx;

    /** The payment IDs of one day's scenario. */
    record Day(LocalDate day, String matched, String feeDiffers, String lostWebhook, String ghost,
               String acrossMidnight, String wrongAmount) { }

    private void at(LocalDate day, String time) {
        clock.set(Instant.parse(day + "T" + time + "Z"));
    }

    private Day injectMismatches(LocalDate day) {
        at(day, "10:00:00");
        String matched = pay("tok_visa", 42000, 6500);
        at(day, "11:42:08");
        String feeDiffers = pay("tok_premium", 12900);           // PSP takes 231, we estimated 206
        at(day, "13:15:40");
        String lostWebhook = pay("tok_lost_webhook", 7900);       // charged; we never heard: still processing
        at(day, "14:31:45");
        String ghost = "pay_GHOST" + day.getDayOfMonth();          // a bug posts a capture the PSP never made
        tx.executeWithoutResult(s -> ledger.post(new Posting("capture", ghost, "EUR", List.of(
                new Posting.Entry("psp_balance", 15500), new Posting.Entry("commission", -15500)))));
        at(day, "17:20:00");
        String wrongAmount = pay("tok_lost_webhook", 9900);       // then a bug posts 90.00 instead of 99.00
        tx.executeWithoutResult(s -> ledger.post(new Posting("capture", wrongAmount, "EUR", List.of(
                new Posting.Entry("psp_balance", 9000), new Posting.Entry("commission", -9000)))));
        at(day, "23:59:58");
        String acrossMidnight = pay("tok_lost_webhook", 23000);   // the PSP captures on day D ...
        at(day.plusDays(1), "00:00:03");
        deliver("msg_" + newKey(), acrossMidnight, "succeeded");  // ... we post it on D+1
        return new Day(day, matched, feeDiffers, lostWebhook, ghost, acrossMidnight, wrongAmount);
    }

    private void runReconciliationFor(LocalDate day) {
        clock.set(day.plusDays(1).atTime(6, 0).toInstant(ZoneOffset.UTC));
        reconciliation.reconcile();
    }

    private List<String> breaks(LocalDate day) {
        return db.sql("SELECT reference || ' ' || kind || ' ' || bin FROM recon_break WHERE day = ? ORDER BY reference")
                .param(day).query(String.class).list();
    }

    @Test
    void everyInjectedMismatchLandsInItsBinAndTheMechanicalOnesAreFixed() {
        Day d = injectMismatches(LocalDate.parse("2026-11-02"));

        runReconciliationFor(d.day());

        assertThat(breaks(d.day())).containsExactlyInAnyOrder(
                d.feeDiffers() + " fee_differs auto",
                d.lostWebhook() + " missing_in_ledger auto",
                d.ghost() + " missing_at_psp unknown",
                d.wrongAmount() + " amount_differs person",
                d.acrossMidnight() + " timing timing");                 // the matched payment is not a break
        // fee: a fee_adjustment of 0.25 brings our fee to the PSP's 2.31
        assertThat(entries(d.feeDiffers())).contains("fee_adjustment psp_fees 25", "fee_adjustment psp_balance -25");
        // lost webhook: asked the PSP, applied "succeeded" through the state machine, posted capture + fee
        assertThat(status(d.lostWebhook())).isEqualTo(PaymentStatus.SUCCEEDED);
        assertThat(entries(d.lostWebhook())).contains("capture psp_balance 7900", "psp_fee psp_fees 136");
        assertThat(count("SELECT count(*) FROM outbox WHERE msg_key = ? AND payload->>'status' = 'succeeded'",
                d.lostWebhook())).isEqualTo(1);
        // the rest wait for a person and change nothing
        assertThat(status(d.wrongAmount())).isEqualTo(PaymentStatus.PROCESSING);
        assertThat(nonZeroCurrencyTotals()).isEmpty();
    }

    @Test
    void reRunningADayImportsNothingTwiceAndPostsNoFixTwice() {
        Day d = injectMismatches(LocalDate.parse("2026-11-05"));
        runReconciliationFor(d.day());
        int lines = count("SELECT count(*) FROM psp_report_line WHERE report_id = ?", "rpt_" + d.day());

        runReconciliationFor(d.day());

        assertThat(lines).isEqualTo(5);                                  // every charge except the ghost
        assertThat(count("SELECT count(*) FROM psp_report_line WHERE report_id = ?", "rpt_" + d.day())).isEqualTo(lines);
        assertThat(count("SELECT count(*) FROM ledger_txn WHERE ref IN (?, ?)", d.feeDiffers(), d.lostWebhook()))
                .isEqualTo(5);                                           // capture + fee each, one fee_adjustment
        assertThat(breaks(d.day())).containsExactlyInAnyOrder(
                d.ghost() + " missing_at_psp unknown",
                d.wrongAmount() + " amount_differs person",
                d.acrossMidnight() + " timing timing",
                d.lostWebhook() + " timing timing");                    // now posted, but on D+1
    }
}
