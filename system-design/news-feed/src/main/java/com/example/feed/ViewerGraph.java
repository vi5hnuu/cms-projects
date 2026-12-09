package com.example.feed;

import java.util.Set;

/** One viewer's connections, read once per request (the per-viewer "graph cache" of article 296). */
record ViewerGraph(String viewer, Set<String> friends, Set<String> follows, Set<String> blocked,
                   Set<String> mutes, Set<Long> lists) {

    /** Blocks work both ways, whoever created them; {@code blocked} holds both directions. */
    boolean blockedEitherWay(String other) {
        return blocked.contains(other);
    }

    boolean muted(String source) {
        return mutes.contains(source);
    }

    /** Is the path that brought this post here still there? (unfriend and unfollow break it) */
    boolean stillConnected(String authorId, Via via) {
        return switch (via) {
            case FRIEND -> friends.contains(authorId);
            case PAGE -> follows.contains(authorId);
            case SELF -> viewer.equals(authorId);
        };
    }

    boolean isFriend(String other) {
        return friends.contains(other);
    }

    boolean inList(Long listId) {
        return listId != null && lists.contains(listId);
    }
}
