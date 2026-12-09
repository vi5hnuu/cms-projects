package com.example.feed;

/** A new connection that needs a backfill: user and other became friends, or user followed page other. */
record GraphEvent(Type type, String userId, String otherId) {
    enum Type { FRIENDED, FOLLOWED }
}
