package com.example.payments;

import java.net.http.HttpClient;
import java.time.Duration;
import java.time.LocalDate;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;

/**
 * The only code that calls the PSP (article 344). Every call that creates something carries a key
 * derived from an ID we committed first, so a retry after an unknown outcome can't act twice.
 */
@Component
public class PspAdapter {
    private final RestClient http;
    private final String baseUrl;
    private final Environment env;

    public PspAdapter(@Value("${psp.base-url}") String baseUrl, @Value("${psp.timeout}") Duration timeout,
                      Environment env) {
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(
                HttpClient.newBuilder().connectTimeout(timeout).build());
        factory.setReadTimeout(timeout);
        this.http = RestClient.builder().requestFactory(factory).build();
        this.baseUrl = baseUrl;
        this.env = env;
    }

    /** Registers the payment at the PSP with the key {@code <payment ID>:create}. */
    public PspPayment createPayment(String paymentId, long amountMinor, String currency) {
        return call(() -> http.post().uri(base() + "/v1/payments")
                .header("Idempotency-Key", paymentId + ":create")
                .body(Map.of("amount", amountMinor, "currency", currency, "reference", paymentId))
                .retrieve().body(PspPayment.class));
    }

    /** Asks the PSP for the truth about one payment (the sweeper's and the reconciler's move). */
    public PspPayment getPayment(String pspRef) {
        return call(() -> http.get().uri(base() + "/v1/payments/{id}", pspRef).retrieve().body(PspPayment.class));
    }

    public SettlementReport downloadSettlementReport(LocalDate day) {
        String csv = call(() -> http.get().uri(base() + "/v1/reports/settlement?day={day}", day)
                .retrieve().body(String.class));
        return SettlementReport.parse(day, csv == null ? "" : csv);
    }

    private interface Call<T> {
        T run();
    }

    private <T> T call(Call<T> call) {
        try {
            return call.run();
        } catch (HttpServerErrorException | ResourceAccessException e) {   // 5xx, timeout, reset
            throw new PspOutcomeUnknown("PSP outcome unknown: " + e.getMessage(), e);
        }
    }

    private String base() {
        if (!baseUrl.isBlank()) return baseUrl;
        return "http://localhost:" + env.getProperty("local.server.port", "8080") + "/fake-psp";
    }
}
