package com.example.shortener.api;

import com.example.shortener.AppProperties;
import com.example.shortener.AppProperties.Account;
import com.example.shortener.links.ApiException;
import com.example.shortener.links.CreateLinkRequest;
import com.example.shortener.links.Link;
import com.example.shortener.links.LinkService;
import com.example.shortener.links.LinkStatus;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** The management API of article 286 at /v1/links. Owner only: other accounts get 404. */
@RestController
public class LinksController {
    static final int MAX_BATCH = 1_000;

    private final LinkService links;
    private final Accounts accounts;
    private final String shortBaseUrl;

    public LinksController(LinkService links, Accounts accounts, AppProperties props) {
        this.links = links;
        this.accounts = accounts;
        this.shortBaseUrl = props.shortBaseUrl();
    }

    @PostMapping("/v1/links")
    ResponseEntity<LinkResponse> create(@RequestAttribute(ApiKeyFilter.ACCOUNT) Account account,
                                        @RequestBody CreateLinkRequest req) {
        accounts.requireCreateAllowed(account);
        Link link = links.create(account.ownerId(), req);
        return ResponseEntity.created(URI.create("/v1/links/" + link.code())).body(LinkResponse.of(link, shortBaseUrl));
    }

    record BatchRequest(List<CreateLinkRequest> links) {}
    record BatchItem(int index, int status, LinkResponse link, ProblemDetail error) {}
    record BatchResponse(List<BatchItem> results) {}

    /** Up to 1,000 creates; one result per item, so some can fail while others succeed. */
    @PostMapping("/v1/links:batch")
    BatchResponse createBatch(@RequestAttribute(ApiKeyFilter.ACCOUNT) Account account, @RequestBody BatchRequest req) {
        if (req.links() == null || req.links().isEmpty() || req.links().size() > MAX_BATCH)
            throw ApiException.badRequest("links must hold 1 to " + MAX_BATCH + " items");
        List<BatchItem> results = new ArrayList<>();
        for (int i = 0; i < req.links().size(); i++) {
            try {
                accounts.requireCreateAllowed(account);
                Link link = links.create(account.ownerId(), req.links().get(i));
                results.add(new BatchItem(i, 201, LinkResponse.of(link, shortBaseUrl), null));
            } catch (ApiException e) {
                results.add(new BatchItem(i, e.status().value(), null, ProblemDetail.forStatusAndDetail(e.status(), e.getMessage())));
            }
        }
        return new BatchResponse(results);
    }

    record Page(List<LinkResponse> links, String nextCursor) {}

    /** Newest first. The cursor is opaque to clients: it encodes the last row's (created_at, code). */
    @GetMapping("/v1/links")
    Page list(@RequestAttribute(ApiKeyFilter.ACCOUNT) Account account,
              @RequestParam(defaultValue = "50") int limit, @RequestParam(required = false) String cursor) {
        if (limit < 1 || limit > 1000) throw ApiException.badRequest("limit must be 1 to 1000");
        Instant beforeAt = null;
        String beforeCode = null;
        if (cursor != null) {
            try {
                String[] parts = new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.UTF_8).split(" ", 2);
                beforeAt = Instant.parse(parts[0]);
                beforeCode = parts[1];
            } catch (RuntimeException e) {
                throw ApiException.badRequest("Invalid cursor");
            }
        }
        List<Link> rows = links.list(account.ownerId(), beforeAt, beforeCode, limit);
        String next = null;
        if (rows.size() == limit) {
            Link last = rows.getLast();
            next = Base64.getUrlEncoder().withoutPadding()
                    .encodeToString((last.createdAt() + " " + last.code()).getBytes(StandardCharsets.UTF_8));
        }
        return new Page(rows.stream().map(l -> LinkResponse.of(l, shortBaseUrl)).toList(), next);
    }

    @GetMapping("/v1/links/{code}")
    LinkResponse get(@RequestAttribute(ApiKeyFilter.ACCOUNT) Account account, @PathVariable String code) {
        return LinkResponse.of(links.get(account.ownerId(), code), shortBaseUrl);
    }

    record PatchRequest(String status, Instant expiresAt) {}

    @PatchMapping("/v1/links/{code}")
    LinkResponse update(@RequestAttribute(ApiKeyFilter.ACCOUNT) Account account, @PathVariable String code,
                        @RequestBody PatchRequest req) {
        LinkStatus status = null;
        if (req.status() != null) {
            try {
                status = LinkStatus.valueOf(req.status().toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException e) {
                throw ApiException.badRequest("status can only be set to active or disabled");
            }
        }
        return LinkResponse.of(links.update(account.ownerId(), code, status, req.expiresAt()), shortBaseUrl);
    }

    @DeleteMapping("/v1/links/{code}")
    ResponseEntity<Void> delete(@RequestAttribute(ApiKeyFilter.ACCOUNT) Account account, @PathVariable String code) {
        links.delete(account.ownerId(), code);
        return ResponseEntity.noContent().build();
    }
}
