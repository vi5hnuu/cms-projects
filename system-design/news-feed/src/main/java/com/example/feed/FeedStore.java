package com.example.feed;

import static java.nio.charset.StandardCharsets.UTF_8;

import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.function.BiConsumer;
import org.springframework.data.redis.connection.RedisZSetCommands;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

/**
 * Redis sorted sets scored by post ID: feed:{user} (pushed entries, capped at 500) and recent:{author}
 * (every author's last 50 post IDs, the source for pulled pages, own posts and backfill).
 */
@Component
class FeedStore {
    static final int FEED_CAP = 500;
    static final int RECENT_CAP = 50;

    private final StringRedisTemplate redis;

    FeedStore(StringRedisTemplate redis) {
        this.redis = redis;
    }

    static String feedKey(String user) {
        return "feed:" + user;
    }

    static String recentKey(String author) {
        return "recent:" + author;
    }

    /** One pipeline: ZADD the entry and trim to 500 in each feed. Adding the same entry again changes nothing. */
    void addAll(Collection<String> users, FeedEntry e) {
        byte[] member = e.member().getBytes(UTF_8);
        pipeline(users, (z, key) -> {
            z.zAdd(key, e.postId(), member);
            z.zRemRange(key, 0, -(FEED_CAP + 1));                 // drop the oldest beyond 500
        });
    }

    /** Replaces whatever entry each feed has for this post (any version) with this one, or adds it. */
    void replace(Collection<String> users, FeedEntry e) {
        byte[] member = e.member().getBytes(UTF_8);
        pipeline(users, (z, key) -> {
            z.zRemRangeByScore(key, e.postId(), e.postId());
            z.zAdd(key, e.postId(), member);
            z.zRemRange(key, 0, -(FEED_CAP + 1));
        });
    }

    void remove(Collection<String> users, long postId) {
        pipeline(users, (z, key) -> z.zRemRangeByScore(key, postId, postId));
    }

    /** Newest first, at most 500. */
    List<FeedEntry> feed(String user) {
        Set<String> members = redis.opsForZSet().reverseRange(feedKey(user), 0, FEED_CAP - 1);
        return members == null ? List.of() : members.stream().map(FeedEntry::parse).toList();
    }

    void addRecent(String author, long postId) {
        byte[] key = recentKey(author).getBytes(UTF_8);
        redis.executePipelined((RedisCallback<Object>) conn -> {
            conn.zSetCommands().zAdd(key, postId, Long.toString(postId).getBytes(UTF_8));
            conn.zSetCommands().zRemRange(key, 0, -(RECENT_CAP + 1));
            return null;
        });
    }

    /** Newest first, at most 50. */
    List<Long> recent(String author) {
        Set<String> ids = redis.opsForZSet().reverseRange(recentKey(author), 0, RECENT_CAP - 1);
        return ids == null ? List.of() : ids.stream().map(Long::parseLong).toList();
    }

    private void pipeline(Collection<String> users, BiConsumer<RedisZSetCommands, byte[]> op) {
        if (users.isEmpty()) return;
        redis.executePipelined((RedisCallback<Object>) conn -> {
            for (String user : users) op.accept(conn.zSetCommands(), feedKey(user).getBytes(UTF_8));
            return null;
        });
    }
}
