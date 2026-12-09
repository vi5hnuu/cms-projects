package com.example.payments;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Clock;
import java.util.Base64;
import java.util.List;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Checks a webhook before any database work (article 344), Standard Webhooks style: an HMAC-SHA256 over
 * {@code id.timestamp.rawBody}, compared in constant time, against every accepted secret (two during a
 * rotation), and a timestamp no more than 5 minutes away from now.
 */
@Component
public class WebhookVerifier {
    static final long TOLERANCE_SECONDS = 300;

    private final List<String> secrets;
    private final Clock clock;
    private final JsonMapper json;

    public WebhookVerifier(@Value("${psp.webhook-secrets}") List<String> secrets, Clock clock, JsonMapper json) {
        this.secrets = secrets;
        this.clock = clock;
        this.json = json;
    }

    public PspEvent verify(HttpHeaders headers, byte[] rawBody) {
        String id = headers.getFirst("webhook-id");
        String timestamp = headers.getFirst("webhook-timestamp");
        String signatures = headers.getFirst("webhook-signature");
        if (id == null || timestamp == null || signatures == null) throw new BadWebhook("missing webhook headers");
        long ts;
        try {
            ts = Long.parseLong(timestamp);
        } catch (NumberFormatException e) {
            throw new BadWebhook("bad timestamp");
        }
        if (Math.abs(clock.instant().getEpochSecond() - ts) > TOLERANCE_SECONDS) {
            throw new BadWebhook("timestamp outside tolerance");          // a replay of an old message
        }
        boolean valid = false;
        for (String secret : secrets) {
            byte[] expected = sign(secret, id, ts, rawBody).getBytes(StandardCharsets.UTF_8);
            for (String given : signatures.split(" ")) {
                valid |= MessageDigest.isEqual(expected, given.getBytes(StandardCharsets.UTF_8));
            }
        }
        if (!valid) throw new BadWebhook("bad signature");
        return parse(id, rawBody);                                        // parse only after verifying
    }

    /** What the PSP computes: {@code v1,} + base64(HMAC-SHA256(secret, id.timestamp.body)). */
    public static String sign(String secret, String id, long timestamp, byte[] rawBody) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(Base64.getDecoder().decode(secret.substring("whsec_".length())), "HmacSHA256"));
            mac.update((id + "." + timestamp + ".").getBytes(StandardCharsets.UTF_8));
            return "v1," + Base64.getEncoder().encodeToString(mac.doFinal(rawBody));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    private PspEvent parse(String id, byte[] rawBody) {
        JsonNode data = json.readTree(rawBody).path("data");
        return new PspEvent(id, data.path("reference").asString(),
                PaymentStatus.fromWire(data.path("status").asString()), data.path("id").asString());
    }
}
