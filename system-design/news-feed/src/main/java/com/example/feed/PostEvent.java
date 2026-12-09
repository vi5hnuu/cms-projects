package com.example.feed;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;

/**
 * One change to a post, written to the outbox in the same transaction as the change. It carries the
 * audience and version the change produced, so fan-out decides "who may see version N" from the event
 * itself, and a feed entry records which version that decision was made for.
 */
record PostEvent(Type type, long postId, String authorId, Audience audience, Long listId, int version,
                 Instant createdAt) {

    enum Type { CREATED, TEXT_EDITED, AUDIENCE_CHANGED, DELETED }

    /** How long ago the post was created: a CREATED event older than FRESH_FOR is backlog. */
    Duration age(Clock clock) {
        return Duration.between(createdAt, clock.instant());
    }
}
