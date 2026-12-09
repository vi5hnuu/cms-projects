package com.example.feed;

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

/** The HTTP contract end to end: publish, read, edit, delete, and the errors. */
class ApiIT extends IntegrationTest {
    @LocalServerPort int port;
    @Autowired JsonMapper json;
    final HttpClient http = HttpClient.newHttpClient();

    HttpResponse<String> call(String method, String path, String user, String body) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body))
                .header("Content-Type", "application/json");
        if (user != null) b.header("X-User", user);
        return http.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void publishReadEditDelete() throws Exception {
        Cast c = cast();
        HttpResponse<String> created = call("POST", "/v1/posts", c.mira(),
                "{\"text\":\"Job interview tomorrow\",\"audience\":{\"type\":\"list\",\"list_id\":" + c.closeFriends() + "}}");
        assertThat(created.statusCode()).isEqualTo(201);
        String id = json.readTree(created.body()).get("post_id").asString();
        assertThat(created.headers().firstValue("Location")).hasValue("/v1/posts/" + id);
        fanout();

        JsonNode page = json.readTree(call("GET", "/v1/feed?mode=ranked&limit=20", c.tomas(), null).body());
        JsonNode item = page.get("items").get(0);
        assertThat(item.get("post").get("id").asString()).isEqualTo(id);
        assertThat(item.get("post").get("author").get("name").asString()).isEqualTo(c.mira());
        assertThat(item.get("post").get("created_at").asString()).isEqualTo("2026-12-09T10:00:00Z");
        assertThat(item.get("reason").asString()).isEqualTo("friend");
        assertThat(page.get("feed_session").asString()).startsWith("s");

        assertThat(call("PATCH", "/v1/posts/" + id, c.jun(), "{\"text\":\"hijack\"}").statusCode()).isEqualTo(404);
        HttpResponse<String> edited = call("PATCH", "/v1/posts/" + id, c.mira(), "{\"audience\":{\"type\":\"friends\"}}");
        assertThat(json.readTree(edited.body()).get("version").asInt()).isEqualTo(2);
        assertThat(call("DELETE", "/v1/posts/" + id, c.mira(), null).statusCode()).isEqualTo(204);
        assertThat(json.readTree(call("GET", "/v1/feed?mode=latest", c.tomas(), null).body()).get("items")).isEmpty();
    }

    @Test
    void listMembersOverHttp() throws Exception {
        Cast c = cast();
        String path = "/v1/me/lists/" + c.closeFriends() + "/members/";
        long interview = listPost(c.mira(), c.closeFriends(), "Job interview tomorrow");
        fanout();
        assertThat(call("PUT", path + c.jun(), c.mira(), null).statusCode()).isEqualTo(204);
        assertThat(call("DELETE", path + c.tomas(), c.mira(), null).statusCode()).isEqualTo(204);
        assertThat(call("DELETE", path + c.jun(), c.tomas(), null).statusCode()).isEqualTo(404);   // not Tomas's list
        fanout();
        assertThat(latest(c.jun())).containsExactly(interview);
        assertThat(latest(c.tomas())).isEmpty();
    }

    @Test
    void badRequestsAreRejected() throws Exception {
        Cast c = cast();
        assertThat(call("GET", "/v1/feed", null, null).statusCode()).isEqualTo(400);              // no caller
        assertThat(call("GET", "/v1/feed?cursor=bm9wZQ", c.mira(), null).statusCode()).isEqualTo(400);
        assertThat(call("GET", "/v1/feed?mode=best", c.mira(), null).statusCode()).isEqualTo(400);
        HttpResponse<String> wrongList = call("POST", "/v1/posts", c.jun(),
                "{\"text\":\"x\",\"audience\":{\"type\":\"list\",\"list_id\":" + c.closeFriends() + "}}");
        assertThat(wrongList.statusCode()).isEqualTo(400);                                      // Mira's list, not Jun's
        assertThat(call("POST", "/v1/posts", c.jun(), "{\"text\":\"x\",\"audience\":{\"type\":\"everyone\"}}")
                .statusCode()).isEqualTo(400);
        assertThat(call("PUT", "/v1/me/friends/u-nobody", c.jun(), null).statusCode()).isEqualTo(404);
    }
}
