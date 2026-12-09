package com.example.feed;

/**
 * A feed entry is a pointer, never a copy: the post's ID, its author, how it got here and the audience
 * version fan-out decided for. Stored in Redis as the member "postId|authorId|via|version", scored by
 * post ID, so the sorted set is in time order and the same entry added twice is one entry.
 */
record FeedEntry(long postId, String authorId, Via via, int audienceVersion) {
    /** Version 0 never matches a post (versions start at 1): no fan-out decision to reuse, run the rule. */
    static final int NOT_DECIDED = 0;

    static FeedEntry of(PostEvent e, Source src) {
        return new FeedEntry(e.postId(), e.authorId(), src.isPage() ? Via.PAGE : Via.FRIEND, e.version());
    }

    /** A candidate read from a recent-post list (a pulled page or the viewer's own posts). */
    static FeedEntry pulled(long postId, String authorId, Via via) {
        return new FeedEntry(postId, authorId, via, NOT_DECIDED);
    }

    String member() {
        return postId + "|" + authorId + "|" + via.name() + "|" + audienceVersion;
    }

    static FeedEntry parse(String member) {
        String[] p = member.split("\\|");
        if (p.length != 4) throw new IllegalArgumentException("not a feed entry: " + member);
        return new FeedEntry(Long.parseLong(p[0]), p[1], Via.valueOf(p[2]), Integer.parseInt(p[3]));
    }
}
