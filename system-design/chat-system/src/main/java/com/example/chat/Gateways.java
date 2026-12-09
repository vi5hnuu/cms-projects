package com.example.chat;

import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** Sends a message to whichever gateway holds a device: a publish on that gateway's Redis channel. */
@Component
public class Gateways {
    private final StringRedisTemplate redis;
    private final JsonMapper json;

    Gateways(StringRedisTemplate redis, JsonMapper json) {
        this.redis = redis;
        this.json = json;
    }

    public void deliver(DeviceRoute d, MessageStored e) {
        ObjectNode envelope = json.createObjectNode();
        envelope.put("device", d.deviceId());
        envelope.put("epoch", d.epoch());
        envelope.set("frame", Frames.message(json, e));
        redis.convertAndSend("deliver:" + d.gatewayId(), json.writeValueAsString(envelope));
    }
}
