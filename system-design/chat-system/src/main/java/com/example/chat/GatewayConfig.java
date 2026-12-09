package com.example.chat;

import java.nio.charset.StandardCharsets;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;
import org.springframework.web.socket.config.annotation.EnableWebSocket;
import org.springframework.web.socket.config.annotation.WebSocketConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry;

@Configuration
@EnableWebSocket
class GatewayConfig implements WebSocketConfigurer {
    private final ChatSocketHandler handler;

    GatewayConfig(ChatSocketHandler handler) {
        this.handler = handler;
    }

    @Override
    public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
        registry.addHandler(handler, "/v1/socket").setAllowedOrigins("*");
    }

    /** This gateway's delivery channel: fan-out workers publish deliver:{gateway-id}, only this gateway listens. */
    @Bean
    RedisMessageListenerContainer deliveries(RedisConnectionFactory redis, @Value("${chat.gateway-id}") String gatewayId) {
        var container = new RedisMessageListenerContainer();
        container.setConnectionFactory(redis);
        container.addMessageListener((message, pattern) -> handler.deliver(new String(message.getBody(), StandardCharsets.UTF_8)),
                new ChannelTopic("deliver:" + gatewayId));
        return container;
    }
}
