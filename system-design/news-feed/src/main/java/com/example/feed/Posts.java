package com.example.feed;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Collection;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * The posts table. In production the read path asks a post cache that the post service updates in the
 * same request (article 296); here it reads the table, which is always current.
 */
@Component
class Posts {
    private final JdbcClient db;

    Posts(JdbcClient db) {
        this.db = db;
    }

    long insert(String author, Audience audience, Long listId, String body, Instant createdAt) {
        return db.sql("""
                INSERT INTO posts (author_id, audience, list_id, body, created_at) VALUES (?, ?, ?, ?, ?)
                RETURNING post_id""")
                .params(author, audience.code(), listId, body, Timestamp.from(createdAt)).query(Long.class).single();
    }

    Optional<PostMeta> lockForUpdate(long postId) {
        return db.sql(SELECT + " WHERE post_id = ? FOR UPDATE").param(postId).query(Posts::meta).optional();
    }

    /** Text and/or audience change; the version goes up by one either way. */
    int update(long postId, String body, Audience audience, Long listId) {
        return db.sql("""
                UPDATE posts SET body = coalesce(?, body), audience = ?, list_id = ?, version = version + 1
                WHERE post_id = ? RETURNING version""")
                .params(body, audience.code(), listId, postId).query(Integer.class).single();
    }

    void markDeleted(long postId, Instant at) {
        db.sql("UPDATE posts SET deleted_at = ? WHERE post_id = ?").params(Timestamp.from(at), postId).update();
    }

    /** Visibility fields for many posts in one query. Posts that don't exist are simply absent. */
    Map<Long, PostMeta> meta(Collection<Long> ids) {
        Map<Long, PostMeta> out = new HashMap<>();
        if (ids.isEmpty()) return out;
        db.sql(SELECT + " WHERE post_id = ANY(?)").param(ids.toArray(Long[]::new)).query(Posts::meta).list()
                .forEach(m -> out.put(m.postId(), m));
        return out;
    }

    /** What a feed item shows: text, author name, time. */
    Map<Long, FeedPage.Post> hydrate(Collection<Long> ids) {
        Map<Long, FeedPage.Post> out = new HashMap<>();
        if (ids.isEmpty()) return out;
        db.sql("""
                SELECT p.post_id, p.author_id, coalesce(u.name, pg.name), p.body, p.created_at FROM posts p
                LEFT JOIN users u ON u.user_id = p.author_id LEFT JOIN pages pg ON pg.page_id = p.author_id
                WHERE p.post_id = ANY(?)""")
                .param(ids.toArray(Long[]::new))
                .query((rs, n) -> new FeedPage.Post(rs.getString(1), new FeedPage.Author(rs.getString(2), rs.getString(3)),
                        rs.getString(4), rs.getTimestamp(5).toInstant()))
                .list().forEach(p -> out.put(Long.parseLong(p.id()), p));
        return out;
    }

    private static final String SELECT =
            "SELECT post_id, author_id, audience, list_id, version, deleted_at IS NOT NULL, created_at FROM posts";

    private static PostMeta meta(ResultSet rs, int n) throws SQLException {
        return new PostMeta(rs.getLong(1), rs.getString(2), Audience.of(rs.getString(3)), rs.getObject(4, Long.class),
                rs.getInt(5), rs.getBoolean(6), rs.getTimestamp(7).toInstant());
    }
}
