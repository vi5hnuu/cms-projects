package com.example.notify;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/** One cell of the preferences grid. The real app API is /v1/me/preferences behind sign-in. */
@RestController
public class PreferencesController {
    private final Preferences preferences;

    PreferencesController(Preferences preferences) {
        this.preferences = preferences;
    }

    public record Choice(boolean enabled) {}

    @PutMapping("/v1/users/{userId}/preferences/{category}/{channel}")
    ResponseEntity<Void> put(@PathVariable String userId, @PathVariable String category,
                             @PathVariable String channel, @RequestBody Choice choice) {
        preferences.set(userId, category, channel, choice.enabled(), "app");
        return ResponseEntity.noContent().build();
    }
}
