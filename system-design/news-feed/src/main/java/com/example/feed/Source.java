package com.example.feed;

/** The author of a post as fan-out sees it: a person (always pushed) or a page with a follower count. */
record Source(String id, boolean isPage, long followers, boolean pulled) {
    static Source person(String id) {
        return new Source(id, false, 0, false);
    }
}
