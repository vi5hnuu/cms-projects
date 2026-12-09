package com.example.payments;

import java.util.ArrayList;
import java.util.List;

/**
 * One balanced ledger transaction (article 344): entries in minor units, debits positive, credits
 * negative, summing to zero. {@code (kind, ref)} names the business event, so it is posted once.
 * Nothing here checks the balance: PostgreSQL does, at COMMIT.
 */
public record Posting(String kind, String ref, String currency, List<Entry> entries) {
    public record Entry(String accountId, long amount) { }

    /** What a PSP event means in money: a capture and the PSP's fee; any other status moves no money. */
    public static List<Posting> forEvent(Payment p, PspEvent event) {
        if (event.newStatus() != PaymentStatus.SUCCEEDED) return List.of();
        List<Entry> capture = new ArrayList<>();
        capture.add(new Entry("psp_balance", p.amountMinor()));                  // money in, held by the PSP
        long commission = 0;
        for (PaymentOrder o : p.orders()) {
            capture.add(new Entry("seller:" + o.sellerId() + ":pending", -(o.amountMinor() - o.feeMinor())));
            commission += o.feeMinor();
        }
        capture.add(new Entry("commission", -commission));
        long fee = Money.estimatedPspFee(p.amountMinor());
        return List.of(
                new Posting("capture", p.paymentId(), p.currency(), capture),
                new Posting("psp_fee", p.paymentId(), p.currency(),
                        List.of(new Entry("psp_fees", fee), new Entry("psp_balance", -fee))));
    }

    /** Reconciliation's fix when the PSP took a different fee than we estimated. */
    public static Posting feeAdjustment(String paymentId, String currency, long difference) {
        return new Posting("fee_adjustment", paymentId, currency,
                List.of(new Entry("psp_fees", difference), new Entry("psp_balance", -difference)));
    }
}
