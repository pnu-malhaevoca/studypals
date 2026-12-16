package com.studypals.studypals.modules.room.application;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.studypals.studypals.modules.room.application.dto.response.ChatMessageResponse;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.stereotype.Component;

/**
 * 방 채팅 이벤트를 Redis Pub/Sub으로 내보낸다. 같은 방 사람이 다른 api 파드에 붙어 있어도 전달되도록,
 * 각 파드가 구독해 자기 웹소켓 연결에 전달한다. Pub/Sub은 구독자가 없으면 메시지를 버리므로
 * 연결이 끊겼다 붙을 때는 Redis Stream에서 이어받는다.
 */
@Component
public class RoomChatBroadcaster {

    public static final String CHANNEL_PREFIX = "chat:room:";

    /** 방이 지워졌다는 이벤트 종류. 받은 파드는 자기 파드에 붙은 그 방의 연결을 모두 닫는다. */
    public static final String EVENT_ROOM_CLOSED = "closed";

    private static final Logger log = LoggerFactory.getLogger(RoomChatBroadcaster.class);

    private final RedisTemplate<String, String> redisTemplate;
    private final ObjectMapper objectMapper;

    public RoomChatBroadcaster(
            @Qualifier("stringRedisTemplate") final RedisTemplate<String, String> redisTemplate,
            final ObjectMapper objectMapper) {
        this.redisTemplate = redisTemplate;
        this.objectMapper = objectMapper;
    }

    public void publishChat(final Long roomId, final ChatMessageResponse message) {
        publish(roomId, Map.of("type", "chat", "message", message));
    }

    /** 방이 지워졌음을 모든 파드에 알린다. 연결이 어느 파드에 붙어 있든 닫히도록 Pub/Sub으로 보낸다. */
    public void publishRoomClosed(final Long roomId) {
        publish(roomId, Map.of("type", EVENT_ROOM_CLOSED));
    }

    private void publish(final Long roomId, final Map<String, Object> event) {
        try {
            redisTemplate.convertAndSend(CHANNEL_PREFIX + roomId, objectMapper.writeValueAsString(event));
        } catch (final Exception e) {
            // 전달 실패가 채팅 저장 성공을 뒤집지 않는다. 웹소켓 수신자는 재연결 때 Stream에서 이어받는다.
            log.warn("방 채팅 이벤트 발행 실패: roomId={}", roomId, e);
        }
    }
}
