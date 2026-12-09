package com.example.feed;

import java.net.URI;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * The HTTP API of article 295, trimmed to what the concepts need. X-User stands in for the
 * authenticated caller (the gateway's job, article 275). The /v1/me/... graph writes stand in for
 * the social graph service.
 */
@RestController
class Api {
    private final PostService postService;
    private final FeedService feedService;
    private final GraphChanges graph;

    Api(PostService postService, FeedService feedService, GraphChanges graph) {
        this.postService = postService;
        this.feedService = feedService;
        this.graph = graph;
    }

    record AudienceBody(Audience type, Long listId) {
    }

    record PostBody(String text, AudienceBody audience) {
    }

    record PostAnswer(String postId, int version) {
        static PostAnswer of(PostEvent e) {
            return new PostAnswer(Long.toString(e.postId()), e.version());
        }
    }

    @PostMapping("/v1/posts")
    ResponseEntity<PostAnswer> publish(@RequestHeader("X-User") String user, @RequestBody PostBody body) {
        if (body.audience() == null) throw new IllegalArgumentException("audience is required");
        PostEvent e = postService.publish(user, body.text(), body.audience().type(), body.audience().listId());
        return ResponseEntity.created(URI.create("/v1/posts/" + e.postId())).body(PostAnswer.of(e));
    }

    @PatchMapping("/v1/posts/{id}")
    PostAnswer edit(@RequestHeader("X-User") String user, @PathVariable long id, @RequestBody PostBody body) {
        AudienceBody a = body.audience();
        return PostAnswer.of(postService.edit(user, id, body.text(), a == null ? null : a.type(), a == null ? null : a.listId()));
    }

    @DeleteMapping("/v1/posts/{id}")
    ResponseEntity<Void> delete(@RequestHeader("X-User") String user, @PathVariable long id) {
        postService.delete(user, id);
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/v1/feed")
    FeedPage feed(@RequestHeader("X-User") String user, @RequestParam(defaultValue = "ranked") String mode,
                  @RequestParam(defaultValue = "20") int limit, @RequestParam(required = false) String cursor) {
        return feedService.read(user, mode, limit, cursor);
    }

    @PutMapping("/v1/me/friends/{other}")
    ResponseEntity<Void> befriend(@RequestHeader("X-User") String user, @PathVariable String other) {
        graph.befriend(user, other);
        return ResponseEntity.noContent().build();
    }

    @DeleteMapping("/v1/me/friends/{other}")
    ResponseEntity<Void> unfriend(@RequestHeader("X-User") String user, @PathVariable String other) {
        graph.unfriend(user, other);
        return ResponseEntity.noContent().build();
    }

    @PutMapping("/v1/me/follows/{page}")
    ResponseEntity<Void> follow(@RequestHeader("X-User") String user, @PathVariable String page) {
        graph.follow(user, page);
        return ResponseEntity.noContent().build();
    }

    @DeleteMapping("/v1/me/follows/{page}")
    ResponseEntity<Void> unfollow(@RequestHeader("X-User") String user, @PathVariable String page) {
        graph.unfollow(user, page);
        return ResponseEntity.noContent().build();
    }

    @PutMapping("/v1/me/lists/{list}/members/{member}")
    ResponseEntity<Void> addToList(@RequestHeader("X-User") String user, @PathVariable long list, @PathVariable String member) {
        graph.addToList(user, list, member);
        return ResponseEntity.noContent().build();
    }

    @DeleteMapping("/v1/me/lists/{list}/members/{member}")
    ResponseEntity<Void> removeFromList(@RequestHeader("X-User") String user, @PathVariable long list, @PathVariable String member) {
        graph.removeFromList(user, list, member);
        return ResponseEntity.noContent().build();
    }

    @PutMapping("/v1/me/blocks/{other}")
    ResponseEntity<Void> block(@RequestHeader("X-User") String user, @PathVariable String other) {
        graph.block(user, other);
        return ResponseEntity.noContent().build();
    }

    @PutMapping("/v1/me/mutes/{source}")
    ResponseEntity<Void> mute(@RequestHeader("X-User") String user, @PathVariable String source) {
        graph.mute(user, source);
        return ResponseEntity.noContent().build();
    }

    @ExceptionHandler(NotFoundException.class)
    ResponseEntity<ProblemDetail> notFound(NotFoundException e) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND).body(ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, e.getMessage()));
    }

    @ExceptionHandler({IllegalArgumentException.class, HttpMessageNotReadableException.class, MissingRequestHeaderException.class})
    ResponseEntity<ProblemDetail> badRequest(Exception e) {
        String detail = switch (e) {
            case HttpMessageNotReadableException m when m.getMostSpecificCause() instanceof IllegalArgumentException bad -> bad.getMessage();
            case HttpMessageNotReadableException m -> "request body is not valid JSON for this endpoint";
            default -> e.getMessage();
        };
        return ResponseEntity.badRequest().body(ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, detail));
    }
}
