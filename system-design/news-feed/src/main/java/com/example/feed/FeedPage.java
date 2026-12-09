package com.example.feed;

import java.time.Instant;
import java.util.List;

/** One page of the feed as the API returns it (article 295, without counts and media). */
record FeedPage(List<Item> items, String nextCursor, String feedSession) {
    record Item(Post post, String reason) {
    }

    record Post(String id, Author author, String text, Instant createdAt) {
    }

    record Author(String id, String name) {
    }
}
