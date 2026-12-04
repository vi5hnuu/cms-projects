package com.example.shortener.redirect;

import com.example.shortener.clicks.ClickBuffer;
import java.net.URI;
import java.time.Duration;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.util.HtmlUtils;

/**
 * GET /{code}, exactly the list in article 287: live -> 301 with a 30-second private cache
 * lifetime; unknown -> 404 no-store; deleted, disabled or expired -> 410 no-store; blocked ->
 * a warning page. HEAD gets the same status and headers and is not counted as a click.
 */
@RestController
public class RedirectController {
    private final LinkLookup links;
    private final ClickBuffer clicks;

    public RedirectController(LinkLookup links, ClickBuffer clicks) {
        this.links = links;
        this.clicks = clicks;
    }

    @GetMapping("/{code}")
    ResponseEntity<?> redirect(@PathVariable String code) {
        Lookup r = links.lookup(code);
        if (r.state() == Lookup.State.ACTIVE) clicks.emit(code);      // into a local buffer; never waits for Kafka
        return answer(code, r);
    }

    @RequestMapping(value = "/{code}", method = RequestMethod.HEAD)
    ResponseEntity<?> head(@PathVariable String code) {
        return answer(code, links.lookup(code));                       // link checkers: same answer, not a click
    }

    private ResponseEntity<?> answer(String code, Lookup r) {
        return switch (r.state()) {
            case ACTIVE -> ResponseEntity.status(HttpStatus.MOVED_PERMANENTLY)
                    .location(URI.create(r.longUrl()))
                    .cacheControl(CacheControl.maxAge(Duration.ofSeconds(30)).cachePrivate())
                    .build();
            case GONE    -> ResponseEntity.status(HttpStatus.GONE).cacheControl(CacheControl.noStore()).build();
            case BLOCKED -> warningPage(code);
            case UNKNOWN -> ResponseEntity.status(HttpStatus.NOT_FOUND).cacheControl(CacheControl.noStore()).build();
        };
    }

    /** 200 with an explanation and no way through to the destination (article 288). */
    private ResponseEntity<String> warningPage(String code) {
        String html = """
                <!doctype html><html><head><meta charset="utf-8"><title>Link blocked</title></head>
                <body><h1>This link was blocked</h1>
                <p>The short link <code>%s</code> pointed to a page reported as malware or phishing,
                so it no longer redirects.</p></body></html>
                """.formatted(HtmlUtils.htmlEscape(code));
        return ResponseEntity.ok().contentType(MediaType.TEXT_HTML).cacheControl(CacheControl.noStore()).body(html);
    }
}
