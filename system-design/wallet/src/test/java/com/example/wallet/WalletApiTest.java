package com.example.wallet;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;

/** The HTTP contract of article 346, end to end through the coordinator and the partitions. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "wallet.data-dir=target/test-data/${random.uuid}")
class WalletApiTest {
    @LocalServerPort int port;
    final HttpClient http = HttpClient.newHttpClient();

    @Test
    void transferOverHttp() throws Exception {
        assertThat(send("PUT", "/v1/wallets/w_10482", null, null).statusCode()).isEqualTo(200);
        assertThat(send("PUT", "/v1/wallets/w_77215", null, null).statusCode()).isEqualTo(200);
        assertThat(send("POST", "/v1/wallets/w_10482/top-ups", "top_501_1",
                "{\"amount\":{\"value\":5000,\"currency\":\"EUR\"}}").statusCode()).isEqualTo(201);

        String dinner = "{\"from_wallet\":\"w_10482\",\"to_wallet\":\"w_77215\","
                + "\"amount\":{\"value\":1840,\"currency\":\"EUR\"},\"note\":\"dinner\"}";
        assertThat(send("POST", "/v1/transfers", null, dinner).statusCode()).isEqualTo(400); // key required

        HttpResponse<String> created = send("POST", "/v1/transfers", "3e5d9a6c", dinner);
        assertThat(created.statusCode()).isEqualTo(201);
        assertThat(created.body()).contains("\"status\":\"completed\"");
        HttpResponse<String> retried = send("POST", "/v1/transfers", "3e5d9a6c", dinner);
        assertThat(retried.statusCode()).isEqualTo(201);
        assertThat(retried.body()).isEqualTo(created.body());

        HttpResponse<String> reused = send("POST", "/v1/transfers", "3e5d9a6c", dinner.replace("1840", "2000"));
        assertThat(reused.statusCode()).isEqualTo(422);
        assertThat(reused.body()).contains("idempotency_key_reused");

        HttpResponse<String> tooMuch = send("POST", "/v1/transfers", "k-2", dinner.replace("1840", "9999"));
        assertThat(tooMuch.statusCode()).isEqualTo(422);
        assertThat(tooMuch.body()).contains("insufficient_funds");

        String id = TransferIds.transfer("w_10482", "3e5d9a6c");
        assertThat(send("GET", "/v1/transfers/" + id, null, null).body())
                .isEqualTo("{\"transfer_id\":\"" + id + "\",\"status\":\"completed\"}");
        assertThat(send("GET", "/v1/wallets/w_10482/balance", null, null).body())
                .isEqualTo("{\"wallet\":\"w_10482\",\"balance\":{\"value\":3160,\"currency\":\"EUR\"}}");
        assertThat(send("GET", "/v1/wallets/w_77215/balance", null, null).body()).contains("\"value\":1840");
        assertThat(send("GET", "/v1/wallets/w_10482/balance?at=2000-01-01T00:00:00Z", null, null).statusCode())
                .isEqualTo(404);                                  // it didn't exist yet
        assertThat(send("GET", "/v1/wallets/w_10482/balance?at=2999-01-01T00:00:00Z", null, null).body())
                .contains("\"value\":3160");
    }

    private HttpResponse<String> send(String method, String path, String key, String body) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .header("Content-Type", "application/json")
                .method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
        if (key != null) {
            b.header("Idempotency-Key", key);
        }
        return http.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }
}
