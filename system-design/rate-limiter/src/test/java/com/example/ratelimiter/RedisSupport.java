package com.example.ratelimiter;

import java.util.List;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.testcontainers.containers.GenericContainer;

/** A real Redis for the integration tests, the same version as docker-compose.yml. */
public final class RedisSupport {

    public static final String IMAGE = "redis:8.12.0";

    private RedisSupport() {}

    public static GenericContainer<?> redis() {
        return new GenericContainer<>(IMAGE).withExposedPorts(6379);
    }

    /** A client outside Spring, for tests that look at keys directly. */
    public static StringRedisTemplate template(GenericContainer<?> redis) {
        var factory = new LettuceConnectionFactory(new RedisStandaloneConfiguration(redis.getHost(), redis.getMappedPort(6379)));
        factory.afterPropertiesSet();
        factory.start();
        return new StringRedisTemplate(factory);
    }

    /** Redis's own clock in ms, the one check_all.lua decides with. */
    public static long redisTime(StringRedisTemplate t) {
        return t.execute((org.springframework.data.redis.core.RedisCallback<Long>) c -> c.serverCommands().time());
    }

    public static List<String> properties(GenericContainer<?> redis) {
        return List.of("spring.data.redis.host=" + redis.getHost(), "spring.data.redis.port=" + redis.getMappedPort(6379));
    }
}
