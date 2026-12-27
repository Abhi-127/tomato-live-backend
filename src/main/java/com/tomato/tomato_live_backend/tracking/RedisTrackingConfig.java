package com.tomato.tomato_live_backend.tracking;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.connection.MessageListener;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.listener.PatternTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;

import java.nio.charset.StandardCharsets;

@Configuration
public class RedisTrackingConfig {

    @Bean
    public RedisMessageListenerContainer redisTrackingListenerContainer(
            RedisConnectionFactory connectionFactory,
            SseHub sseHub) {
        RedisMessageListenerContainer container = new RedisMessageListenerContainer();
        container.setConnectionFactory(connectionFactory);

        MessageListener listener = (message, pattern) -> {
            String channel = new String(message.getChannel(), StandardCharsets.UTF_8);
            String payload = new String(message.getBody(), StandardCharsets.UTF_8);
            if (channel.startsWith("order:track:")) {
                String orderId = channel.substring("order:track:".length());
                sseHub.publish(orderId, "update", payload);
            }
        };

        container.addMessageListener(listener, new PatternTopic("order:track:*"));
        return container;
    }
}