package com.example.payments;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

/** Article 343: idempotent payment creation, and article 344: an unknown PSP outcome retried with the same key. */
class CreatePaymentIT extends IntegrationTest {

    @Test
    void theServerComputesTheAmountAndRegistersThePaymentAtThePsp() {
        Response r = createPayment(newKey(), newCheckout(42000, 6500));

        assertThat(r.status()).isEqualTo(201);
        assertThat(r.text("status")).isEqualTo("requires_payment_method");
        assertThat(r.body().path("amount").path("value").asLong()).isEqualTo(48500);
        assertThat(r.text("psp_ref")).startsWith("psp_");
        assertThat(db.sql("SELECT fee_minor FROM payment_order WHERE payment_id = ? ORDER BY amount_minor DESC")
                .param(r.text("payment_id")).query(Long.class).list()).containsExactly(4200L, 650L);   // 10% commission
    }

    @Test
    void aRetryWithTheSameKeyReturnsTheSamePayment() {
        String key = newKey();
        String checkout = newCheckout(42000, 6500);

        Response first = createPayment(key, checkout);
        Response retry = createPayment(key, checkout);

        assertThat(retry.status()).isEqualTo(201);
        assertThat(retry.text("payment_id")).isEqualTo(first.text("payment_id"));
        assertThat(retry.text("psp_ref")).isEqualTo(first.text("psp_ref"));
        assertThat(count("SELECT count(*) FROM payment WHERE checkout_id = ?", checkout)).isEqualTo(1);
        assertThat(fakePsp.paymentsFor(first.text("payment_id"))).isEqualTo(1);
    }

    @Test
    void aNewKeyForAPaidCheckoutIs409WithTheExistingPayment() {
        String checkout = newCheckout(6500);
        Response first = createPayment(newKey(), checkout);

        Response secondTab = createPayment(newKey(), checkout);

        assertThat(secondTab.status()).isEqualTo(409);
        assertThat(secondTab.text("payment_id")).isEqualTo(first.text("payment_id"));
    }

    @Test
    void theSameKeyWithADifferentBodyIs422() {
        String key = newKey();
        String checkout = newCheckout(6500);
        createPayment(key, checkout);

        Response r = createPayment(key, checkout, "https://evil.example.com/return");

        assertThat(r.status()).isEqualTo(422);
        assertThat(count("SELECT count(*) FROM payment WHERE checkout_id = ?", checkout)).isEqualTo(1);
    }

    @Test
    void unknownCheckoutIs404AndAMissingKeyIs400() {
        assertThat(createPayment(newKey(), "chk_NOPE").status()).isEqualTo(404);
        assertThat(post("/v1/payments", Map.of(), Map.of("checkout_id", newCheckout(100), "return_url", "x")).status())
                .isEqualTo(400);
    }

    @Test
    void twentyConcurrentRetriesCreateOnePaymentHereAndOneAtThePsp() throws Exception {
        String key = newKey();
        String checkout = newCheckout(42000, 6500);
        List<Callable<Response>> calls = IntStream.range(0, 20)
                .<Callable<Response>>mapToObj(i -> () -> createPayment(key, checkout)).toList();

        List<Response> responses = concurrently(calls);

        assertThat(responses).extracting(Response::status).containsOnly(201);
        assertThat(responses).extracting(r -> r.text("payment_id")).containsOnly(responses.getFirst().text("payment_id"));
        assertThat(count("SELECT count(*) FROM payment WHERE checkout_id = ?", checkout)).isEqualTo(1);
        assertThat(fakePsp.paymentsFor(responses.getFirst().text("payment_id"))).isEqualTo(1);
    }

    @Test
    void anUnknownPspOutcomeIsRetriedWithTheSameDerivedKeyAndChargesOnce() {
        String key = newKey();
        String checkout = newCheckout(7900);
        post("/fake-psp/v1/faults/fail-next-create", Map.of(), Map.of());

        Response lost = createPayment(key, checkout);              // the PSP acted, then answered 503

        assertThat(lost.status()).isEqualTo(503);
        String paymentId = lost.text("payment_id");
        assertThat(status(paymentId)).isEqualTo(PaymentStatus.CREATED);      // we don't know: no guess either way
        assertThat(fakePsp.paymentsFor(paymentId)).isEqualTo(1);

        Response retry = createPayment(key, checkout);             // same Idempotency-Key -> same <id>:create

        assertThat(retry.status()).isEqualTo(201);
        assertThat(retry.text("payment_id")).isEqualTo(paymentId);
        assertThat(retry.text("status")).isEqualTo("requires_payment_method");
        assertThat(fakePsp.paymentsFor(paymentId)).isEqualTo(1);   // still one payment at the PSP
    }

    /** Runs the tasks on threads released at the same instant. */
    static <T> List<T> concurrently(List<Callable<T>> tasks) throws Exception {
        CountDownLatch start = new CountDownLatch(1);
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<T>> futures = tasks.stream().map(t -> pool.submit(() -> {
                start.await();
                return t.call();
            })).toList();
            start.countDown();
            List<T> results = new java.util.ArrayList<>();
            for (Future<T> f : futures) results.add(f.get());
            return results;
        }
    }
}
