package com.example.feed;

import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

/**
 * Ranked feed sessions (article 295): the ordered entries of one ranking, kept 30 minutes, so later
 * pages are a lookup by position instead of a new ranking that would repeat and skip posts.
 */
@Component
class SessionStore {
    static final Duration LIFETIME = Duration.ofMinutes(30);
    static final int SNAPSHOT_SIZE = 200;

    private final StringRedisTemplate redis;

    SessionStore(StringRedisTemplate redis) {
        this.redis = redis;
    }

    String create(List<FeedEntry> ranked) {
        String id = "s" + UUID.randomUUID().toString().substring(0, 8);
        String key = key(id);
        List<String> members = ranked.stream().limit(SNAPSHOT_SIZE).map(FeedEntry::member).toList();
        if (members.isEmpty()) members = List.of("");          // an empty feed is still a session
        redis.opsForList().rightPushAll(key, members);
        redis.expire(key, LIFETIME);
        return id;
    }

    /** Entries at positions [from, from + count); empty Optional if the session expired. */
    Optional<List<FeedEntry>> read(String id, int from, int count) {
        List<String> members = redis.opsForList().range(key(id), from, from + count - 1L);
        if (members == null || members.isEmpty() && !Boolean.TRUE.equals(redis.hasKey(key(id)))) return Optional.empty();
        return Optional.of(members.stream().filter(m -> !m.isEmpty()).map(FeedEntry::parse).toList());
    }

    private static String key(String id) {
        return "session:" + id;
    }
}
