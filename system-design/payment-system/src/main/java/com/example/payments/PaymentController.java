package com.example.payments;

import java.net.URI;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

/** The buyer-facing API from article 343: create a payment, read its outcome. */
@RestController
public class PaymentController {
    record Amount(long value, String currency) { }

    record OrderView(String orderId, long sellerId, Amount amount) { }

    record PaymentView(String paymentId, String status, Amount amount, List<OrderView> orders, String pspRef,
                       String clientSecret) {
        static PaymentView of(Payment p) {
            return new PaymentView(p.paymentId(), p.status().wire(), new Amount(p.amountMinor(), p.currency()),
                    p.orders().stream().map(o -> new OrderView(o.orderId(), o.sellerId(),
                            new Amount(o.amountMinor(), p.currency()))).toList(), p.pspRef(), p.clientSecret());
        }
    }

    private final PaymentService service;
    private final Payments payments;

    public PaymentController(PaymentService service, Payments payments) {
        this.service = service;
        this.payments = payments;
    }

    /** 201 for the first request and for every retry with the same key (the stored payment, as it is now). */
    @PostMapping("/v1/payments")
    ResponseEntity<PaymentView> create(@RequestHeader("Idempotency-Key") String idemKey,
                                       @RequestBody PaymentService.CreateRequest req) {
        Payment p = service.create(idemKey, req);
        return ResponseEntity.created(URI.create("/v1/payments/" + p.paymentId())).body(PaymentView.of(p));
    }

    @GetMapping("/v1/payments/{paymentId}")
    PaymentView get(@PathVariable String paymentId) {
        return payments.find(paymentId).map(PaymentView::of)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "unknown payment", paymentId));
    }
}
