package com.studypals.studypals.modules.room.websocket;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.listener.PatternTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;
import org.springframework.web.socket.config.annotation.EnableWebSocket;
import org.springframework.web.socket.config.annotation.WebSocketConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry;

import com.studypals.studypals.modules.room.application.RoomChatBroadcaster;

@Configuration
@EnableWebSocket
public class WebSocketConfig implements WebSocketConfigurer {

    private final ChatWebSocketHandler chatHandler;
    private final ChatHandshakeInterceptor handshakeInterceptor;

    public WebSocketConfig(
            final ChatWebSocketHandler chatHandler,
            final ChatHandshakeInterceptor handshakeInterceptor) {
        this.chatHandler = chatHandler;
        this.handshakeInterceptor = handshakeInterceptor;
    }

    @Override
    public void registerWebSocketHandlers(final WebSocketHandlerRegistry registry) {
        registry.addHandler(chatHandler, "/api/ws/chat")
                .addInterceptors(handshakeInterceptor)
                // 출처 검사는 ChatHandshakeInterceptor가 한다. Spring 기본 검사는 요청 스킴까지 비교하는데, TLS를 앞단에서
                // 끝내는 프록시 뒤에서는 스킴이 달라 정상 요청도 막힌다. 여기서는 열어 두고 호스트 기준으로 직접 검사한다.
                .setAllowedOriginPatterns("*");
    }

    /** 채팅 Pub/Sub 구독. 이 파드에 붙은 연결에만 전달한다. */
    @Bean
    public RedisMessageListenerContainer chatListenerContainer(
            final RedisConnectionFactory connectionFactory, final RoomChatSubscriber subscriber) {
        final RedisMessageListenerContainer container = new RedisMessageListenerContainer();
        container.setConnectionFactory(connectionFactory);
        container.addMessageListener(subscriber, new PatternTopic(RoomChatBroadcaster.CHANNEL_PREFIX + "*"));
        return container;
    }
}
