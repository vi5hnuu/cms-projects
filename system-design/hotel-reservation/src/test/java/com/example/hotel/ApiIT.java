package com.example.hotel;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** The HTTP contract of article 331's table, end to end. */
class ApiIT extends IntegrationTest {
    @LocalServerPort int port;
    @Autowired JsonMapper json;
    final HttpClient http = HttpClient.newHttpClient();

    @Test
    void holdConfirmCancelOverHttp() throws Exception {
        long hotel = newHotel(MAR_13, MAR_15, 10, 1, 0);
        String body = "{\"hotel_id\":" + hotel + ",\"room_type\":\"STD-QUEEN\",\"check_in\":\"2027-03-13\","
                + "\"check_out\":\"2027-03-15\",\"rooms\":1}";
        String key = newKey();

        assertThat(post("/v1/reservations", null, body).statusCode()).isEqualTo(400);      // no Idempotency-Key

        HttpResponse<String> created = post("/v1/reservations", key, body);
        assertThat(created.statusCode()).isEqualTo(201);
        JsonNode held = json.readTree(created.body());
        String id = held.get("reservation_id").asString();
        assertThat(created.headers().firstValue("Location")).hasValue("/v1/reservations/" + id);
        assertThat(held.get("status").asString()).isEqualTo("held");
        assertThat(held.get("hold_expires_at").asString()).isEqualTo("2027-02-02T10:31:10Z");
        assertThat(held.get("total").get("amount_minor").asLong()).isEqualTo(20000);

        HttpResponse<String> repeat = post("/v1/reservations", key, body);                  // double click
        assertThat(repeat.statusCode()).isEqualTo(201);
        assertThat(json.readTree(repeat.body())).isEqualTo(held);

        HttpResponse<String> reused = post("/v1/reservations", key, body.replace("\"rooms\":1", "\"rooms\":2"));
        assertThat(reused.statusCode()).isEqualTo(422);
        assertThat(reused.body()).contains("idempotency-key-reused");

        HttpResponse<String> backwards = post("/v1/reservations", newKey(), body.replace("2027-03-15", "2027-03-12"));
        assertThat(backwards.statusCode()).isEqualTo(400);
        assertThat(backwards.body()).contains("check_out must be after check_in");

        HttpResponse<String> declined = post("/v1/reservations/" + id + ":confirm", newKey(),
                "{\"payment_method\":\"tok_decline\"}");
        assertThat(declined.statusCode()).isEqualTo(402);
        assertThat(declined.body()).contains("payment-declined");

        HttpResponse<String> confirmed = post("/v1/reservations/" + id + ":confirm", newKey(),
                "{\"payment_method\":\"tok_ok\"}");
        assertThat(confirmed.statusCode()).isEqualTo(200);
        assertThat(json.readTree(confirmed.body()).get("confirmation_code").asString()).startsWith(hotel + "-");

        assertThat(json.readTree(get("/v1/reservations/" + id).body()).get("status").asString()).isEqualTo("confirmed");

        HttpResponse<String> cancelled = post("/v1/reservations/" + id + ":cancel", null, "");
        assertThat(cancelled.statusCode()).isEqualTo(200);
        assertThat(post("/v1/reservations/" + id + ":cancel", null, "").statusCode()).isEqualTo(200);
        assertThat(reserved(hotel, MAR_13)).isZero();
    }

    @Test
    void aSoldOutNightAnswers409() throws Exception {
        long hotel = newHotel(MAR_13, MAR_14, 10, 1, 11);                                     // full
        HttpResponse<String> soldOut = post("/v1/reservations", newKey(), "{\"hotel_id\":" + hotel
                + ",\"room_type\":\"STD-QUEEN\",\"check_in\":\"2027-03-13\",\"check_out\":\"2027-03-14\",\"rooms\":1}");
        assertThat(soldOut.statusCode()).isEqualTo(409);
        assertThat(soldOut.body()).contains("sold-out");
        assertThat(get("/v1/reservations/rsv_NOPE").statusCode()).isEqualTo(404);
    }

    private HttpResponse<String> post(String path, String key, String body) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(body));
        if (key != null) b.header("Idempotency-Key", key);
        return http.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> get(String path) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)).build(),
                HttpResponse.BodyHandlers.ofString());
    }
}
