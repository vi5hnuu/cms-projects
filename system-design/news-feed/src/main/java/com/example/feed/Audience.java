package com.example.feed;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;
import java.util.Locale;

/** Who may see a post (article 295). Written in lower case in JSON and in the database. */
enum Audience {
    PUBLIC, FRIENDS, LIST, ONLY_ME;

    @JsonValue
    String code() {
        return name().toLowerCase(Locale.ROOT);
    }

    @JsonCreator
    static Audience of(String code) {
        try {
            return valueOf(code.toUpperCase(Locale.ROOT));
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("audience type must be public, friends, list or only_me");
        }
    }
}
