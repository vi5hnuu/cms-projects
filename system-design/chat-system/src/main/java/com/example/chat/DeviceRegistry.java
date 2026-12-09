package com.example.chat;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * The device registry of article 299, in Redis: hash devices:{user}, field device -> "gw|epoch", and one
 * liveness lease per gateway, gw:{id}, with a 10 s expiry renewed every 3 s. Soft state: every error it
 * can make only delays a message, because the message was stored first.
 */
@Component
public class DeviceRegistry {
    static final Duration LEASE = Duration.ofSeconds(10);

    // Delete the field only if it still names this connection; a newer registration is left alone.
    private static final RedisScript<Long> DELETE_IF_SAME = RedisScript.of("""
            if redis.call('HGET', KEYS[1], ARGV[1]) == ARGV[2] then
              return redis.call('HDEL', KEYS[1], ARGV[1])
            end
            return 0""", Long.class);

    private final StringRedisTemplate redis;
    private final String gatewayId;

    DeviceRegistry(StringRedisTemplate redis, @Value("${chat.gateway-id}") String gatewayId) {
        this.redis = redis;
        this.gatewayId = gatewayId;
    }

    @Scheduled(fixedRate = 3_000)
    public void renewLease() {
        redis.opsForValue().set("gw:" + gatewayId, "alive", LEASE);
    }

    public void register(String userId, DeviceRoute route) {
        redis.opsForHash().put("devices:" + userId, route.deviceId(), route.gatewayId() + "|" + route.epoch());
    }

    /** Called by the old connection's cleanup; returns false if a newer connection already replaced it. */
    public boolean unregister(String userId, DeviceRoute route) {
        Long deleted = redis.execute(DELETE_IF_SAME, List.of("devices:" + userId),
                route.deviceId(), route.gatewayId() + "|" + route.epoch());
        return deleted != null && deleted == 1;
    }

    /** The user's connected devices, skipping entries whose gateway's lease has expired. */
    public List<DeviceRoute> devices(String userId) {
        Map<String, Boolean> alive = new HashMap<>();
        List<DeviceRoute> routes = new ArrayList<>();
        redis.<String, String>opsForHash().entries("devices:" + userId).forEach((device, value) -> {
            String gw = value.substring(0, value.indexOf('|'));
            long epoch = Long.parseLong(value.substring(value.indexOf('|') + 1));
            if (alive.computeIfAbsent(gw, g -> redis.hasKey("gw:" + g))) routes.add(new DeviceRoute(device, gw, epoch));
        });
        return routes;
    }
}
