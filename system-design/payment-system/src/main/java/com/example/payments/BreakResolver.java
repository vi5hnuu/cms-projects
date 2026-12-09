package com.example.payments;

import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Fixes the breaks with a known, mechanical cause; the rest stay in their bin for a person (article 345).
 * Every fix is a new ledger transaction with a unique (kind, ref), so a re-run can't post it twice.
 */
@Component
public class BreakResolver {
    private final PspAdapter psp;
    private final TransactionTemplate tx;
    private final Payments payments;
    private final Ledger ledger;
    private final Outbox outbox;

    public BreakResolver(PspAdapter psp, TransactionTemplate tx, Payments payments, Ledger ledger, Outbox outbox) {
        this.psp = psp;
        this.tx = tx;
        this.payments = payments;
        this.ledger = ledger;
        this.outbox = outbox;
    }

    public void resolve(Break b) {
        switch (b.kind()) {
            case FEE_DIFFERS -> tx.executeWithoutResult(s ->
                    ledger.post(Posting.feeAdjustment(b.reference(), b.currency(), b.pspFee() - b.ourFee())));
            case MISSING_IN_LEDGER -> {
                // The webhook was lost: ask the PSP and apply its answer through the normal state machine,
                // which posts the capture and fee exactly as the webhook would have.
                PspEvent event = PspEvent.lookup(psp.getPayment(b.pspRef()));
                tx.executeWithoutResult(s -> payments.transition(event.paymentId(), event.newStatus())
                        .ifPresent(p -> {
                            ledger.post(Posting.forEvent(p, event));
                            outbox.add(PaymentEvents.changed(p));
                        }));
            }
            case TIMING, AMOUNT_DIFFERS, MISSING_AT_PSP -> { }     // clears itself, or waits for a person
        }
    }
}
