package com.example.feed;

import java.time.Clock;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/** Reads of the social graph: who receives a post, and what one viewer is connected to. */
@Component
class Graph {
    private final JdbcClient db;
    private final Clock clock;

    Graph(JdbcClient db, Clock clock) {
        this.db = db;
        this.clock = clock;
    }

    Source source(String authorId) {
        return db.sql("SELECT page_id, followers, pulled FROM pages WHERE page_id = ?").param(authorId)
                .query((rs, n) -> new Source(rs.getString(1), true, rs.getLong(2), rs.getBoolean(3)))
                .optional().orElseGet(() -> Source.person(authorId));
    }

    /**
     * Who gets this version of the post pushed: the author's friends (or a page's followers) who are in
     * the event's audience and not in a block with the author either way.
     */
    Receivers receivers(PostEvent e) {
        boolean page = source(e.authorId()).isPage();
        String sql = switch (e.audience()) {
            case ONLY_ME -> null;
            case PUBLIC -> page ? FOLLOWERS : FRIENDS;
            case FRIENDS -> page ? null : FRIENDS;
            case LIST -> page ? null
                    : FRIENDS + " AND EXISTS (SELECT 1 FROM list_members m WHERE m.list_id = :list AND m.member_id = c.id)";
        };
        if (sql == null) return new Receivers(List.of());
        return new Receivers(db.sql(sql + " ORDER BY c.id").param("author", e.authorId())
                .param("list", e.listId()).query(String.class).list());
    }

    private static final String NOT_BLOCKED =
            " AND NOT EXISTS (SELECT 1 FROM blocks b WHERE (b.blocker_id, b.blocked_id) IN ((:author, c.id), (c.id, :author)))";
    private static final String FRIENDS =
            "SELECT c.id FROM (SELECT friend_id AS id FROM friendships WHERE user_id = :author) c WHERE true" + NOT_BLOCKED;
    private static final String FOLLOWERS =
            "SELECT c.id FROM (SELECT user_id AS id FROM follows WHERE page_id = :author) c WHERE true" + NOT_BLOCKED;

    /** Everyone a post from this source may have been pushed to, whatever its audience: for cleanup. */
    List<String> connections(Source src) {
        String sql = src.isPage() ? "SELECT user_id FROM follows WHERE page_id = ? ORDER BY 1"
                : "SELECT friend_id FROM friendships WHERE user_id = ? ORDER BY 1";
        return db.sql(sql).param(src.id()).query(String.class).list();
    }

    ViewerGraph forViewer(String viewer) {
        return new ViewerGraph(viewer,
                set("SELECT friend_id FROM friendships WHERE user_id = ?", viewer),
                set("SELECT page_id FROM follows WHERE user_id = ?", viewer),
                set("SELECT blocked_id FROM blocks WHERE blocker_id = ? UNION SELECT blocker_id FROM blocks WHERE blocked_id = ?",
                        viewer, viewer),
                set("SELECT muted_id FROM mutes WHERE user_id = ?", viewer),
                new HashSet<>(db.sql("SELECT list_id FROM list_members WHERE member_id = ?").param(viewer)
                        .query(Long.class).list()));
    }

    /** Followed pages whose posts are read at feed-build time: pulled now, or pushed again for under 3 days. */
    List<String> pulledPagesFollowedBy(String viewer) {
        return db.sql("""
                SELECT p.page_id FROM follows f JOIN pages p ON p.page_id = f.page_id
                WHERE f.user_id = ? AND (p.pulled OR p.pulled_until > ?) ORDER BY 1""")
                .params(viewer, java.sql.Timestamp.from(clock.instant())).query(String.class).list();
    }

    private Set<String> set(String sql, Object... params) {
        return new HashSet<>(db.sql(sql).params(params).query(String.class).list());
    }
}
