package com.example.hotel;

import com.example.hotel.PaymentOutcome.Status;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.springframework.stereotype.Component;

/**
 * An in-process stand-in for the payment provider. The token picks the bank's behaviour:
 * <ul>
 *   <li>{@code tok_ok}: approved at once;</li>
 *   <li>{@code tok_decline}: declined at once;</li>
 *   <li>{@code tok_slow}: the bank approves after 5 s, longer than our 4 s timeout, so the caller sees
 *       UNKNOWN although the money is taken;</li>
 *   <li>{@code tok_3ds}: the bank wants 3-D Secure and the guest never finishes it: PENDING until cancelled.</li>
 * </ul>
 * Like a real provider it is idempotent per key: the key names the payment, so a repeat gets the same
 * payment back and is never charged twice. Only after a decline may the same payment be tried with
 * another card.
 */
@Component
public class FakePaymentProvider implements PaymentProvider {
    static final Duration SLOW_BANK = Duration.ofSeconds(5);

    private final Map<String, Payment> payments = new ConcurrentHashMap<>();

    private static final class Payment {
        final CompletableFuture<PaymentOutcome> answer = new CompletableFuture<>();   // what pay() hears
        Status state = Status.PENDING;                                              // what the bank knows
        String paymentId;
        int charges;

        synchronized void approve() {
            if (state != Status.PENDING) return;   // cancelled meanwhile: the bank never takes the money
            state = Status.APPROVED;
            paymentId = "pay_" + UUID.randomUUID();
            charges++;
            answer.complete(PaymentOutcome.approved(paymentId));
        }

        synchronized void decline() {
            state = Status.DECLINED;
            answer.complete(PaymentOutcome.declined());
        }

        synchronized PaymentOutcome now() {
            return state == Status.APPROVED ? PaymentOutcome.approved(paymentId) : new PaymentOutcome(state, null);
        }
    }

    @Override
    public PaymentOutcome pay(String providerKey, long amountMinor, String paymentToken, Duration timeout) {
        Payment p = payments.compute(providerKey, (k, earlier) ->
                earlier != null && earlier.now().status() != Status.DECLINED ? earlier : start(paymentToken));
        try {
            return p.answer.get(timeout.toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            return PaymentOutcome.unknown();                 // no answer in time: NOT a decline
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return PaymentOutcome.unknown();
        } catch (ExecutionException e) {
            return PaymentOutcome.unknown();
        }
    }

    private Payment start(String token) {
        Payment p = new Payment();
        switch (token) {
            case "tok_ok" -> p.approve();
            case "tok_slow" -> CompletableFuture.delayedExecutor(SLOW_BANK.toMillis(), TimeUnit.MILLISECONDS)
                    .execute(p::approve);
            case "tok_3ds" -> p.answer.complete(PaymentOutcome.pending());   // waits for the guest
            default -> p.decline();
        }
        return p;
    }

    @Override
    public PaymentOutcome lookup(String providerKey) {
        Payment p = payments.get(providerKey);
        return p == null ? PaymentOutcome.unknown() : p.now();   // never reached us: unknown, not declined
    }

    @Override
    public PaymentOutcome cancel(String providerKey) {
        Payment p = payments.get(providerKey);
        if (p == null) return PaymentOutcome.declined();         // nothing to take
        synchronized (p) {
            if (p.state == Status.APPROVED) return p.now();      // too late: the money was taken
            p.decline();
            return PaymentOutcome.declined();
        }
    }

    /** How many times money was taken for this key (tests check it is never more than once). */
    public int charges(String providerKey) {
        Payment p = payments.get(providerKey);
        if (p == null) return 0;
        synchronized (p) {
            return p.charges;
        }
    }
}
