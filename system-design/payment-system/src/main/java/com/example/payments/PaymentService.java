package com.example.payments;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.HexFormat;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Creates payments (article 343): claim the key and store the payment in one transaction, then register
 * it at the PSP with a key derived from the payment ID. A retry with the same Idempotency-Key gets the
 * same payment; if the PSP's answer was lost, the retry repeats the PSP call with the same derived key.
 */
@Service
public class PaymentService {
    public record CreateRequest(String checkoutId, String returnUrl) { }

    private static final SecureRandom RANDOM = new SecureRandom();
    private static final char[] BASE32 = "0123456789ABCDEFGHJKMNPQRSTVWXYZ".toCharArray();

    private final Checkouts checkouts;
    private final Payments payments;
    private final PspAdapter psp;
    private final TransactionTemplate tx;

    public PaymentService(Checkouts checkouts, Payments payments, PspAdapter psp, TransactionTemplate tx) {
        this.checkouts = checkouts;
        this.payments = payments;
        this.psp = psp;
        this.tx = tx;
    }

    public Payment create(String idemKey, CreateRequest req) {
        if (idemKey.isBlank()) throw new ApiException(HttpStatus.BAD_REQUEST, "Idempotency-Key is empty", null);
        var checkout = checkouts.find(req.checkoutId())
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "unknown checkout", null));
        String hash = hash(req);
        // The buyer comes from the checkout here; in production, from the session token. Keys are per buyer.
        Payment payment = tx.execute(s -> payments.findByKey(checkout.buyerId(), idemKey)
                .orElseGet(() -> {
                    Payment fresh = newPayment(checkout, hash);
                    if (payments.insert(fresh, idemKey)) return fresh;
                    return payments.findByKey(checkout.buyerId(), idemKey)   // a concurrent twin won the key
                            .orElseThrow(() -> new ApiException(HttpStatus.CONFLICT, "checkout already has a payment",
                                    payments.paymentIdForCheckout(checkout.checkoutId()).orElse(null)));
                }));
        if (!payment.requestHash().equals(hash)) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT,
                    "Idempotency-Key was used with a different request", payment.paymentId());
        }
        if (payment.pspRef() == null) {                 // first attempt, or the last PSP answer was lost
            try {
                PspPayment registered = psp.createPayment(payment.paymentId(), payment.amountMinor(), payment.currency());
                payments.registered(payment.paymentId(), registered.id(), registered.clientSecret());
            } catch (PspOutcomeUnknown e) {
                throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE,
                        "PSP outcome unknown; retry with the same Idempotency-Key", payment.paymentId());
            }
        }
        return payments.find(payment.paymentId()).orElseThrow();
    }

    private static Payment newPayment(Checkouts.Checkout c, String hash) {
        List<PaymentOrder> orders = c.items().stream()
                .map(i -> new PaymentOrder(i.orderId(), i.sellerId(), i.amountMinor(), Money.commission(i.amountMinor())))
                .toList();
        return new Payment(newId(), c.buyerId(), c.checkoutId(), hash, c.total(), c.currency(),
                PaymentStatus.CREATED, null, null, orders);
    }

    private static String newId() {
        StringBuilder id = new StringBuilder("pay_");
        for (int i = 0; i < 10; i++) id.append(BASE32[RANDOM.nextInt(BASE32.length)]);
        return id.toString();
    }

    private static String hash(CreateRequest req) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest((req.checkoutId() + "\n" + req.returnUrl()).getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
