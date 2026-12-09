package com.example.payments;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import tools.jackson.databind.json.JsonMapper;

/** Article 344's webhook checks, without a server: HMAC over raw bytes, 5-minute window, two secrets. */
class WebhookVerifierTest {
    static final String NEW = "whsec_cHNwLWVuZHBvaW50LXNlY3JldC0yMDI2LTEy";
    static final String OLD = "whsec_cHNwLWVuZHBvaW50LXNlY3JldC0yMDI2LTA2";
    static final Instant T = Instant.parse("2026-12-02T10:00:00Z");
    static final byte[] BODY = """
            {"type":"payment.succeeded","data":{"id":"psp_1","reference":"pay_01JRB6T9QH","status":"succeeded"}}"""
            .getBytes(StandardCharsets.UTF_8);

    final WebhookVerifier verifier = new WebhookVerifier(List.of(NEW, OLD), Clock.fixed(T.plusSeconds(2), ZoneOffset.UTC),
            JsonMapper.builder().build());

    static HttpHeaders headers(String id, long ts, String signature) {
        HttpHeaders h = new HttpHeaders();
        h.add("webhook-id", id);
        h.add("webhook-timestamp", Long.toString(ts));
        h.add("webhook-signature", signature);
        return h;
    }

    @Test
    void aGenuineEventIsParsedAfterVerifying() {
        long ts = T.getEpochSecond();
        PspEvent e = verifier.verify(headers("msg_7Hq2", ts, WebhookVerifier.sign(NEW, "msg_7Hq2", ts, BODY)), BODY);

        assertThat(e).isEqualTo(new PspEvent("msg_7Hq2", "pay_01JRB6T9QH", PaymentStatus.SUCCEEDED, "psp_1"));
    }

    @Test
    void aChangedBodyFails() {
        long ts = T.getEpochSecond();
        String sig = WebhookVerifier.sign(NEW, "msg_7Hq3", ts, BODY);
        byte[] respaced = new String(BODY, StandardCharsets.UTF_8).replace(":", ": ").getBytes(StandardCharsets.UTF_8);

        assertThatThrownBy(() -> verifier.verify(headers("msg_7Hq3", ts, sig), respaced)).hasMessage("bad signature");
    }

    @Test
    void anOldMessageIsRefusedBeforeItsSignatureIsChecked() {
        long ts = T.getEpochSecond() - 1200;
        String sig = WebhookVerifier.sign(NEW, "msg_6Zp9", ts, BODY);

        assertThatThrownBy(() -> verifier.verify(headers("msg_6Zp9", ts, sig), BODY))
                .hasMessage("timestamp outside tolerance");
    }

    @Test
    void bothSecretsAreAcceptedDuringARotationAndAnyListedSignatureCounts() {
        long ts = T.getEpochSecond();
        String oldSig = WebhookVerifier.sign(OLD, "msg_7Hq4", ts, BODY);

        assertThat(verifier.verify(headers("msg_7Hq4", ts, "v1,bm9wZQ== " + oldSig), BODY).id()).isEqualTo("msg_7Hq4");

        WebhookVerifier newOnly = new WebhookVerifier(List.of(NEW), Clock.fixed(T, ZoneOffset.UTC), JsonMapper.builder().build());
        assertThatThrownBy(() -> newOnly.verify(headers("msg_7Hq4", ts, oldSig), BODY)).hasMessage("bad signature");
    }
}
