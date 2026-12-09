package com.example.idgen;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** The HTTP API of the running app, whose LeaseKeeper claims a number in region 1 at start. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(Postgres.class)
class IdApiIT {
    @LocalServerPort int port;
    final HttpClient http = HttpClient.newHttpClient();
    final JsonMapper json = JsonMapper.builder().build();

    HttpResponse<String> send(String method, String path, String body) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
        if (body != null) b.header("Content-Type", "application/json");
        return http.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }

    @BeforeEach
    void leaseClaimed() {
        await().atMost(Duration.ofSeconds(15))
                .until(() -> send("GET", "/actuator/health/readiness", null).statusCode() == 200);
    }

    @Test
    void generatesIncreasingIdsAsStrings() throws Exception {
        HttpResponse<String> r = send("POST", "/v1/ids:generate", "{\"count\": 3}");
        assertThat(r.statusCode()).isEqualTo(200);
        JsonNode ids = json.readTree(r.body()).get("ids");
        assertThat(ids).hasSize(3);
        assertThat(ids.get(0).isString()).isTrue();
        long a = Long.parseLong(ids.get(0).asString()), b = Long.parseLong(ids.get(1).asString()),
             c = Long.parseLong(ids.get(2).asString());
        assertThat(a).isLessThan(b);
        assertThat(b).isLessThan(c);

        JsonNode decoded = json.readTree(send("GET", "/v1/ids/" + a, null).body());
        assertThat(decoded.get("region").asInt()).isEqualTo(1);
    }

    @Test
    void countOutsideOneToAThousandIs400() throws Exception {
        assertThat(send("POST", "/v1/ids:generate", "{\"count\": 0}").statusCode()).isEqualTo(400);
        assertThat(send("POST", "/v1/ids:generate", "{\"count\": 1001}").statusCode()).isEqualTo(400);
        assertThat(send("POST", "/v1/ids:generate", "{\"count\": 1000}").statusCode()).isEqualTo(200);
    }

    @Test
    void decodesTheArticleExample() throws Exception {
        assertThat(json.readTree(send("GET", "/v1/ids/119738991108444167", null).body()))
                .isEqualTo(json.readTree("""
                        {"id": "119738991108444167", "time": "2026-11-27T10:00:00.123Z",
                         "region": 1, "node": 5, "sequence": 7}"""));
    }
}
