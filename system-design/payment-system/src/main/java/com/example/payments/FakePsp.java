package com.example.payments;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.client.RestClient;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.json.JsonMapper;

/**
 * A stand-in PSP, served by this same app under /fake-psp so the demo needs one container. Our code
 * reaches it only over HTTP through {@link PspAdapter}, as it would a real PSP. It keeps payments in
 * memory, is idempotent per key, signs webhooks the Standard Webhooks way and sends each one
 * {@code fake-psp.webhook-copies} times.
 *
 * <p>{@code POST /payments/{id}/confirm} plays the buyer's browser typing a card into the PSP's form.
 * The token picks what the card does:
 * <ul>
 *   <li>{@code tok_visa}: captured; fee 1.4% + 0.25 (our price list);</li>
 *   <li>{@code tok_premium}: captured; fee 1.6% + 0.25 (higher interchange: our estimate will be off);</li>
 *   <li>{@code tok_decline}: insufficient funds; back to requires_payment_method;</li>
 *   <li>{@code tok_lost_webhook}: captured, but the success webhook never arrives (the payment stays
 *       processing until someone asks the PSP).</li>
 * </ul>
 */
@RestController
@RequestMapping("/fake-psp/v1")
public class FakePsp {
    private static final Logger log = LoggerFactory.getLogger(FakePsp.class);

    private static final class Charge {
        final String id = "psp_" + UUID.randomUUID().toString().replace("-", "").substring(0, 14);
        final String reference;
        final long amount;
        final String currency;
        String status = "requires_payment_method";
        Long fee;
        Instant capturedAt;

        Charge(String reference, long amount, String currency) {
            this.reference = reference;
            this.amount = amount;
            this.currency = currency;
        }

        synchronized PspPayment view() {
            return new PspPayment(id, reference, status, amount, currency, fee, "secret_" + id, capturedAt);
        }
    }

    record CreateRequest(long amount, String currency, String reference) { }

    record ConfirmRequest(String token) { }

    private final Map<String, Charge> byKey = new ConcurrentHashMap<>();
    private final Map<String, Charge> byId = new ConcurrentHashMap<>();
    private final AtomicBoolean failNextCreate = new AtomicBoolean();
    private final RestClient http = RestClient.create();
    private final Clock clock;
    private final JsonMapper json;
    private final Environment env;
    private final String signingSecret;
    private final String webhookUrl;
    private final int webhookCopies;

    public FakePsp(Clock clock, JsonMapper json, Environment env,
                   @Value("${fake-psp.signing-secret}") String signingSecret,
                   @Value("${fake-psp.webhook-url}") String webhookUrl,
                   @Value("${fake-psp.webhook-copies}") int webhookCopies) {
        this.clock = clock;
        this.json = json;
        this.env = env;
        this.signingSecret = signingSecret;
        this.webhookUrl = webhookUrl;
        this.webhookCopies = webhookCopies;
    }

    /** Creates a payment, or returns the one already created with this key. */
    @PostMapping("/payments")
    PspPayment create(@RequestHeader("Idempotency-Key") String key, @RequestBody CreateRequest req) {
        Charge charge = byKey.computeIfAbsent(key, k -> {
            Charge c = new Charge(req.reference(), req.amount(), req.currency());
            byId.put(c.id, c);
            return c;
        });
        if (failNextCreate.getAndSet(false)) {             // acted, but the answer is lost
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "simulated failure after acting");
        }
        return charge.view();
    }

    /** The PSP's payments for one of our references (how we find a payment once its key has expired). */
    @GetMapping("/payments")
    List<PspPayment> search(@RequestParam String reference) {
        return byId.values().stream().filter(c -> c.reference.equals(reference)).map(Charge::view).toList();
    }

    @GetMapping("/payments/{id}")
    PspPayment get(@PathVariable String id) {
        return find(id).view();
    }

    /** The buyer's browser submits a card to the PSP's form; the PSP reports the outcome by webhook. */
    @PostMapping("/payments/{id}/confirm")
    PspPayment confirm(@PathVariable String id, @RequestBody ConfirmRequest req) {
        Charge c = find(id);
        boolean captured;
        synchronized (c) {
            if (!c.status.equals("requires_payment_method")) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "payment is " + c.status);
            }
            long rate = switch (req.token()) {
                case "tok_visa", "tok_lost_webhook" -> 140;
                case "tok_premium" -> 160;
                case "tok_decline" -> -1;
                default -> throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "unknown token");
            };
            captured = rate > 0;
            if (captured) {
                c.status = "succeeded";
                c.fee = Money.pct(c.amount, rate) + 25;
                c.capturedAt = clock.instant();
            }
        }
        send(c, "processing");
        if (!req.token().equals("tok_lost_webhook")) send(c, captured ? "succeeded" : "requires_payment_method");
        return c.view();
    }

    /** The day's itemized report: one line per captured charge, with the fee actually taken. */
    @GetMapping(value = "/reports/settlement", produces = "text/csv")
    String settlementReport(@RequestParam LocalDate day) {
        Instant from = day.atStartOfDay(ZoneOffset.UTC).toInstant();
        Instant to = from.plusSeconds(86_400);
        List<PspPayment> rows = new ArrayList<>(byId.values().stream().map(Charge::view)
                .filter(p -> p.capturedAt() != null && !p.capturedAt().isBefore(from) && p.capturedAt().isBefore(to))
                .sorted(Comparator.comparing(PspPayment::capturedAt)).toList());
        StringBuilder csv = new StringBuilder(SettlementReport.HEADER).append('\n');
        for (PspPayment p : rows) {
            csv.append(String.join(",", "rpt_" + day, p.reference(), p.id(), "charge", Long.toString(p.amount()),
                    Long.toString(p.fee()), p.currency(), p.capturedAt().toString())).append('\n');
        }
        return csv.toString();
    }

    /** Test hook: the next create acts, then answers 503, so the caller can't know it worked. */
    @PostMapping("/faults/fail-next-create")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void failNextCreate() {
        failNextCreate.set(true);
    }

    /** How many payments the PSP holds for our reference (tests check it never exceeds one). */
    public long paymentsFor(String reference) {
        return byId.values().stream().filter(c -> c.reference.equals(reference)).count();
    }

    private Charge find(String id) {
        Charge c = byId.get(id);
        if (c == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "no such payment");
        return c;
    }

    /** Sends one signed event, {@code webhookCopies} times: at least once, as real PSPs do. */
    private void send(Charge c, String status) {
        String msgId = "msg_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        long ts = clock.instant().getEpochSecond();
        byte[] body = json.writeValueAsBytes(Map.of("type", "payment." + status, "data", Map.of(
                "id", c.id, "reference", c.reference, "status", status, "amount", c.amount, "currency", c.currency)));
        for (int i = 0; i < webhookCopies; i++) {
            try {
                int code = http.post().uri(url()).contentType(MediaType.APPLICATION_JSON)
                        .header("webhook-id", msgId)
                        .header("webhook-timestamp", Long.toString(ts))
                        .header("webhook-signature", WebhookVerifier.sign(signingSecret, msgId, ts, body))
                        .body(body).retrieve().toBodilessEntity().getStatusCode().value();
                log.info("webhook {} payment.{} for {}: copy {}/{} -> {}", msgId, status, c.reference, i + 1,
                        webhookCopies, code);
            } catch (RuntimeException e) {
                log.warn("webhook {} delivery failed: {}", msgId, e.getMessage());   // a real PSP retries for days
            }
        }
    }

    private String url() {
        if (!webhookUrl.isBlank()) return webhookUrl;
        return "http://localhost:" + env.getProperty("local.server.port", "8080") + "/psp/events";
    }
}
