package com.example.payments;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.Environment;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Base of every integration test: identical annotations, so Spring caches one context and one PostgreSQL
 * container for all of them. Each test makes its own checkouts, so tests never share payments.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(Containers.class)
@ActiveProfiles("test")
abstract class IntegrationTest {
    static final Instant START = Instant.parse("2026-12-10T10:00:00Z");
    private static final AtomicLong IDS = new AtomicLong(1000);

    @Autowired TestClock clock;
    @Autowired JdbcClient db;
    @Autowired JsonMapper json;
    @Autowired Environment env;
    @Autowired FakePsp fakePsp;
    @Autowired Payments payments;
    @Autowired Ledger ledger;
    @Value("#{'${psp.webhook-secrets}'.split(',')[0]}") String currentSecret;
    @Value("#{'${psp.webhook-secrets}'.split(',')[1]}") String previousSecret;

    final RestClient http = RestClient.create();

    record Response(int status, JsonNode body) {
        String text(String field) {
            return body.path(field).asString();
        }
    }

    @BeforeEach
    void resetClock() {
        clock.set(START);
    }

    /** A new checkout for buyer 3307 with one order per amount (sellers 118, 131, 245, ...); returns its ID. */
    String newCheckout(long... amounts) {
        String checkoutId = "chk_T" + IDS.incrementAndGet();
        db.sql("INSERT INTO checkout VALUES (?, 3307, 'EUR')").param(checkoutId).update();
        long[] sellers = {118, 131, 245, 302};
        for (int i = 0; i < amounts.length; i++) {
            db.sql("INSERT INTO checkout_item VALUES (?, ?, ?, ?)")
                    .params("ord_T" + IDS.incrementAndGet(), checkoutId, sellers[i], amounts[i]).update();
        }
        return checkoutId;
    }

    static String newKey() {
        return UUID.randomUUID().toString();
    }

    Response createPayment(String key, String checkoutId) {
        return createPayment(key, checkoutId, "https://market.example.com/checkout/" + checkoutId + "/return");
    }

    Response createPayment(String key, String checkoutId, String returnUrl) {
        return post("/v1/payments", Map.of("Idempotency-Key", key),
                Map.of("checkout_id", checkoutId, "return_url", returnUrl));
    }

    /** Creates a payment and has the buyer submit a card with the given test token at the fake PSP. */
    String pay(String token, long... amounts) {
        Response created = createPayment(newKey(), newCheckout(amounts));
        post("/fake-psp/v1/payments/" + created.text("psp_ref") + "/confirm", Map.of(), Map.of("token", token));
        return created.text("payment_id");
    }

    Response post(String path, Map<String, String> headers, Object body) {
        return http.post().uri(url(path)).headers(h -> headers.forEach(h::add))
                .contentType(MediaType.APPLICATION_JSON).body(body)
                .exchange((req, res) -> new Response(res.getStatusCode().value(), readBody(res.getBody().readAllBytes())));
    }

    /** Delivers a PSP event signed with {@code secret}, as the PSP would; returns the HTTP status. */
    int deliver(String msgId, String paymentId, String status, long timestamp, String secret, boolean tamper) {
        String body = """
                {"type":"payment.%s","data":{"id":"psp_x","reference":"%s","status":"%s","amount":48500,"currency":"EUR"}}"""
                .formatted(status, paymentId, status);
        String signature = WebhookVerifier.sign(secret, msgId, timestamp, body.getBytes(StandardCharsets.UTF_8));
        if (tamper) body = body.replace("48500", "4850");
        return http.post().uri(url("/psp/events")).contentType(MediaType.APPLICATION_JSON)
                .header("webhook-id", msgId).header("webhook-timestamp", Long.toString(timestamp))
                .header("webhook-signature", signature).body(body)
                .exchange((req, res) -> res.getStatusCode().value());
    }

    int deliver(String msgId, String paymentId, String status) {
        return deliver(msgId, paymentId, status, clock.instant().getEpochSecond(), currentSecret, false);
    }

    PaymentStatus status(String paymentId) {
        return payments.find(paymentId).orElseThrow().status();
    }

    /** The ledger transactions posted for a reference, as "kind account amount" lines. */
    List<String> entries(String ref) {
        return db.sql("""
                SELECT t.kind || ' ' || e.account_id || ' ' || e.amount FROM ledger_txn t JOIN ledger_entry e USING (txn_id)
                WHERE t.ref = ? ORDER BY e.entry_id""").param(ref).query(String.class).list();
    }

    int count(String sql, Object... params) {
        return db.sql(sql).params(params).query(Integer.class).single();
    }

    /** The invariant of double entry: every currency's entries sum to zero over the whole ledger. */
    List<Long> nonZeroCurrencyTotals() {
        return db.sql("SELECT sum(amount) FROM ledger_entry GROUP BY currency HAVING sum(amount) <> 0")
                .query(Long.class).list();
    }

    private JsonNode readBody(byte[] bytes) {
        return bytes.length == 0 ? json.createObjectNode() : json.readTree(bytes);
    }

    private String url(String path) {
        return "http://localhost:" + env.getProperty("local.server.port") + path;
    }
}
