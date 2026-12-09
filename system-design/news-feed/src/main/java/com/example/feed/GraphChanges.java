package com.example.feed;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Graph writes, standing in for the graph service. New connections queue a backfill on the changes lane
 * in the same transaction. Removals queue nothing: the read-time check hides the posts at once, and old
 * entries age out of the 500-entry feed (production also runs cleanup for them, article 296).
 */
@Component
class GraphChanges {
    /** After a page goes back to push, readers keep pulling its recent list this long (article 296). */
    static final Duration KEEP_PULLING = Duration.ofDays(3);

    private final JdbcClient db;
    private final Graph graph;
    private final FanoutPolicy policy;
    private final Lanes lanes;
    private final OutboxRelay outbox;
    private final Clock clock;

    GraphChanges(JdbcClient db, Graph graph, FanoutPolicy policy, Lanes lanes, OutboxRelay outbox, Clock clock) {
        this.outbox = outbox;
        this.db = db;
        this.graph = graph;
        this.policy = policy;
        this.lanes = lanes;
        this.clock = clock;
    }

    @Transactional
    void befriend(String user, String other) {
        requireUser(user);
        requireUser(other);
        if (user.equals(other)) throw new IllegalArgumentException("can't befriend yourself");
        int added = db.sql("INSERT INTO friendships VALUES (?, ?), (?, ?) ON CONFLICT DO NOTHING")
                .params(user, other, other, user).update();
        if (added > 0) lanes.send(Lanes.CHANGES, user, new GraphEvent(GraphEvent.Type.FRIENDED, user, other));
    }

    @Transactional
    void unfriend(String user, String other) {
        db.sql("DELETE FROM friendships WHERE (user_id, friend_id) IN ((?, ?), (?, ?))")
                .params(user, other, other, user).update();
    }

    @Transactional
    void follow(String user, String page) {
        requireUser(user);
        lockPage(page);
        if (db.sql("INSERT INTO follows VALUES (?, ?) ON CONFLICT DO NOTHING").params(user, page).update() == 0) return;
        Source src = countFollower(page, +1);
        if (!src.pulled()) lanes.send(Lanes.CHANGES, page, new GraphEvent(GraphEvent.Type.FOLLOWED, user, page));
    }

    @Transactional
    void unfollow(String user, String page) {
        lockPage(page);
        if (db.sql("DELETE FROM follows WHERE user_id = ? AND page_id = ?").params(user, page).update() == 0) return;
        countFollower(page, -1);
    }

    @Transactional
    void block(String user, String other) {
        requireUser(user);
        db.sql("INSERT INTO blocks VALUES (?, ?) ON CONFLICT DO NOTHING").params(user, other).update();
    }

    @Transactional
    void mute(String user, String source) {
        requireUser(user);
        db.sql("INSERT INTO mutes VALUES (?, ?) ON CONFLICT DO NOTHING").params(user, source).update();
    }

    @Transactional
    void addToList(String owner, long listId, String member) {
        requireOwnList(owner, listId);
        requireUser(member);
        if (db.sql("INSERT INTO list_members VALUES (?, ?) ON CONFLICT DO NOTHING").params(listId, member).update() > 0)
            listChanged(listId);
    }

    @Transactional
    void removeFromList(String owner, long listId, String member) {
        requireOwnList(owner, listId);
        if (db.sql("DELETE FROM list_members WHERE list_id = ? AND member_id = ?").params(listId, member).update() > 0)
            listChanged(listId);
    }

    /**
     * A list's members are part of the audience of every post shared with it. Without a new version, entries
     * already in a removed member's feed would still match and pass the read-time check (article 296). So the
     * change bumps those posts' versions and is fanned out like an audience change: narrow or widen.
     */
    private void listChanged(long listId) {
        db.sql("""
                UPDATE posts SET version = version + 1 WHERE list_id = ? AND deleted_at IS NULL
                RETURNING post_id, author_id, version, created_at""").param(listId)
                .query((rs, n) -> new PostEvent(PostEvent.Type.AUDIENCE_CHANGED, rs.getLong(1), rs.getString(2),
                        Audience.LIST, listId, rs.getInt(3), rs.getTimestamp(4).toInstant()))
                .list().forEach(outbox::append);
    }

    private void requireOwnList(String owner, long listId) {
        if (db.sql("SELECT count(*) FROM lists WHERE list_id = ? AND owner_id = ?").params(listId, owner)
                .query(Integer.class).single() == 0) throw new NotFoundException("no list " + listId + " of " + owner);
    }

    /** Updates the follower count and, if the policy says so, the page's push/pull mode. */
    private Source countFollower(String page, int delta) {
        db.sql("UPDATE pages SET followers = followers + ? WHERE page_id = ?").params(delta, page).update();
        Source src = graph.source(page);
        boolean pulled = policy.pulled(src);
        if (pulled != src.pulled()) {
            // push -> pull: entries already in feeds stay. pull -> push: keep pulling the recent list for
            // 3 days, because followers' feeds don't hold the page's posts from its pulled period.
            Timestamp until = pulled ? null : Timestamp.from(clock.instant().plus(KEEP_PULLING));
            db.sql("UPDATE pages SET pulled = ?, pulled_until = ? WHERE page_id = ?").params(pulled, until, page).update();
        }
        return new Source(page, true, src.followers(), pulled);
    }

    private void lockPage(String page) {
        db.sql("SELECT 1 FROM pages WHERE page_id = ? FOR UPDATE").param(page).query(Integer.class).optional()
                .orElseThrow(() -> new NotFoundException("no page " + page));
    }

    private void requireUser(String user) {
        if (db.sql("SELECT count(*) FROM users WHERE user_id = ?").param(user).query(Integer.class).single() == 0)
            throw new NotFoundException("no user " + user);
    }
}
