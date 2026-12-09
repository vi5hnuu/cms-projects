package com.example.payments;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.support.TransactionTemplate;

/** Article 344: PostgreSQL keeps the books balanced, append-only and idempotent, whatever the code does. */
class LedgerIT extends IntegrationTest {
    @Autowired TransactionTemplate tx;

    private static Posting release(String ref, long debit, long credit) {
        return new Posting("release", ref, "EUR", List.of(
                new Posting.Entry("seller:118:pending", debit), new Posting.Entry("seller:118:available", -credit)));
    }

    @Test
    void anUnbalancedTransactionIsRefusedAtCommitAndLeavesNothing() {
        String ref = "ord_" + newKey();

        assertThatThrownBy(() -> tx.executeWithoutResult(s -> ledger.post(release(ref, 37800, 37880))))
                .rootCause().hasMessageContaining("does not balance: -80 EUR");

        assertThat(count("SELECT count(*) FROM ledger_txn WHERE ref = ?", ref)).isZero();
        assertThat(nonZeroCurrencyTotals()).isEmpty();
    }

    @Test
    void theSamePostingTwiceIsPostedOnce() {
        String ref = "ord_" + newKey();

        var first = tx.execute(s -> ledger.post(release(ref, 37800, 37800)));
        var again = tx.execute(s -> ledger.post(release(ref, 37800, 37800)));

        assertThat(first).isPresent();
        assertThat(again).isEmpty();
        assertThat(entries(ref)).hasSize(2);
    }

    @Test
    void entriesCannotBeEditedOrDeleted() {
        String paymentId = pay("tok_visa", 6500);

        assertThatThrownBy(() -> db.sql("""
                UPDATE ledger_entry SET amount = 1 WHERE txn_id IN (SELECT txn_id FROM ledger_txn WHERE ref = ?)""")
                .param(paymentId).update()).hasMessageContaining("append-only");
        assertThatThrownBy(() -> db.sql("""
                DELETE FROM ledger_entry WHERE txn_id IN (SELECT txn_id FROM ledger_txn WHERE ref = ?)""")
                .param(paymentId).update()).hasMessageContaining("append-only");
    }

    @Test
    void balancesExplainThemselves() {
        // After a capture of 65.00 (commission 10%) the PSP holds 65.00 - fee, which is exactly
        // what we owe the seller plus our commission minus the fee: assets = liabilities + revenue - expenses.
        String paymentId = pay("tok_visa", 6500);

        List<String> e = entries(paymentId);
        assertThat(e).contains("capture psp_balance 6500", "capture seller:118:pending -5850",
                "capture commission -650", "psp_fee psp_fees 116", "psp_fee psp_balance -116");
        assertThat(nonZeroCurrencyTotals()).isEmpty();
    }
}
