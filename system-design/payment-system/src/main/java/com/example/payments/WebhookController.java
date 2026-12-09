package com.example.payments;

import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

/**
 * Receives the PSP's webhooks (article 344). Verification happens before any database work; the inbox
 * row, the status change, the ledger postings and the outbox message then commit together, which is
 * what makes a repeated delivery harmless.
 */
@RestController
public class WebhookController {
    private final WebhookVerifier verifier;
    private final TransactionTemplate tx;
    private final Inbox inbox;
    private final Payments payments;
    private final Ledger ledger;
    private final Outbox outbox;

    public WebhookController(WebhookVerifier verifier, TransactionTemplate tx, Inbox inbox, Payments payments,
                             Ledger ledger, Outbox outbox) {
        this.verifier = verifier;
        this.tx = tx;
        this.inbox = inbox;
        this.payments = payments;
        this.ledger = ledger;
        this.outbox = outbox;
    }

    @PostMapping("/psp/events")
    ResponseEntity<Void> onEvent(@RequestHeader HttpHeaders headers, @RequestBody byte[] rawBody) {
        PspEvent event = verifier.verify(headers, rawBody);        // signature + 5-minute window, else 400
        tx.executeWithoutResult(status -> {
            if (!inbox.record(event.id())) return;                 // seen before: a duplicate delivery
            payments.transition(event.paymentId(), event.newStatus())   // compare-and-set from allowed states
                    .ifPresent(p -> {
                        ledger.post(Posting.forEvent(p, event));   // unique (kind, ref): posted once
                        outbox.add(PaymentEvents.changed(p));
                    });
        });
        return ResponseEntity.ok().build();
    }
}
