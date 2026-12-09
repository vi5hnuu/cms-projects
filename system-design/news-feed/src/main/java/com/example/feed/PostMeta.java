package com.example.feed;

import java.time.Instant;

/** The fields the visibility rule needs, read in one batch per feed build (the "post cache" of 296). */
record PostMeta(long postId, String authorId, Audience audience, Long listId, int version, boolean deleted,
                Instant createdAt) {
}
