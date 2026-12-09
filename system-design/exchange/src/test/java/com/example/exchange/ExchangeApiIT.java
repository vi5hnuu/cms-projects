package com.example.exchange;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.exchange.InboundMessage.Cancel;
import com.example.exchange.InboundMessage.NewOrder;
import com.example.exchange.InboundMessage.Replace;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** The HTTP API of the running app: the article's 15 messages over the wire, then a replay of the input log. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ExchangeApiIT {
    @LocalServerPort int port;
    final HttpClient http = HttpClient.newHttpClient();
    final JsonMapper json = JsonMapper.builder().build();

    HttpResponse<String> send(String method, String path, String body) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
        if (body != null) b.header("Content-Type", "application/json");
        return http.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void articleScenarioOverHttpThenReplayIsIdentical() throws Exception {
        List<String> lines = new ArrayList<>();
        long lastSeq = 0;
        for (InboundMessage m : Fixtures.ARTICLE) {
            HttpResponse<String> r = switch (m) {
                case NewOrder n -> send("POST", "/orders", """
                        {"member": "%s", "side": "%s", "qty": %d, "price": %d, "tif": "%s"}"""
                        .formatted(n.member(), n.side(), n.qty(), n.price(), n.tif()));
                case Replace p -> send("PUT", "/orders/" + p.orderId(), """
                        {"qty": %d, "price": %d}""".formatted(p.qty(), p.price()));
                case Cancel c -> send("DELETE", "/orders/" + c.orderId(), null);
            };
            assertThat(r.statusCode()).isEqualTo(200);
            JsonNode body = json.readTree(r.body());
            assertThat(body.get("inputSeq").asLong()).isEqualTo(++lastSeq);
            body.get("events").forEach(e -> lines.add(e.asString()));
        }
        assertThat(lines).isEqualTo(Fixtures.ARTICLE_LINES);

        assertThat(json.readTree(send("GET", "/book", null).body())).isEqualTo(json.readTree("""
                {"asks": [{"price": 4131, "qty": 400, "orders": [12]}],
                 "bids": [{"price": 4125, "qty": 300, "orders": [2]}]}"""));

        JsonNode replay = json.readTree(send("GET", "/replay", null).body());
        assertThat(replay.get("inputs").asLong()).isEqualTo(15);
        assertThat(replay.get("outputs").asLong()).isEqualTo(23);
        assertThat(replay.get("identical").asBoolean()).isTrue();
        assertThat(replay.get("replayHash")).isEqualTo(replay.get("liveHash"));
    }

    @Test
    void invalidOrdersAreRejectedBeforeTheSequencer() throws Exception {
        assertThat(send("POST", "/orders", """
                {"member": "LARK", "side": "BUY", "qty": 0, "price": 4129}""").statusCode()).isEqualTo(400);
        assertThat(send("POST", "/orders", """
                {"member": "LARK", "side": "BUY", "qty": 100, "price": -1}""").statusCode()).isEqualTo(400);
        assertThat(send("POST", "/orders", """
                {"side": "BUY", "qty": 100, "price": 4129}""").statusCode()).isEqualTo(400);
    }
}
