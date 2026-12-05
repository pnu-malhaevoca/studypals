package com.studypals.studypals.modules.room.websocket;

import org.springframework.beans.factory.annotation.Value;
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

    // 같은 출처(nginx가 /api를 프록시)에서만 연결한다. 프록시 뒤에서는 요청의 스킴이 달라 기본 출처 검사가 맞지 않아,
    // 패턴으로 지정한다. 쿠키는 SameSite=Lax라 다른 사이트에서 연결을 시도해도 로그인 쿠키가 실리지 않는다.
    // 더 좁히려면 CHAT_WS_ALLOWED_ORIGINS에 쉼표로 구분한 출처를 넣는다.
    private final String[] allowedOriginPatterns;

    public WebSocketConfig(
            final ChatWebSocketHandler chatHandler,
            final ChatHandshakeInterceptor handshakeInterceptor,
            @Value("${chat.websocket.allowed-origin-patterns:*}") final String[] allowedOriginPatterns) {
        this.chatHandler = chatHandler;
        this.handshakeInterceptor = handshakeInterceptor;
        this.allowedOriginPatterns = allowedOriginPatterns;
    }

    @Override
    public void registerWebSocketHandlers(final WebSocketHandlerRegistry registry) {
        registry.addHandler(chatHandler, "/api/ws/chat")
                .addInterceptors(handshakeInterceptor)
                .setAllowedOriginPatterns(allowedOriginPatterns);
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
