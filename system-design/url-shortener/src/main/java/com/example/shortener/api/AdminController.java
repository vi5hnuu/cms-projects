package com.example.shortener.api;

import com.example.shortener.links.LinkService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

/** Trust and safety's action (article 288): block a link; visitors then get the warning page. */
@RestController
public class AdminController {
    private final LinkService links;

    public AdminController(LinkService links) {
        this.links = links;
    }

    @PostMapping("/internal/v1/links/{code}/block")
    ResponseEntity<Void> block(@PathVariable String code) {
        links.block(code);
        return ResponseEntity.noContent().build();
    }
}
