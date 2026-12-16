package com.studypals.studypals.room.application;

import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.studypals.studypals.modules.room.application.RoomChatBroadcaster;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.RedisTemplate;

class RoomChatBroadcasterTest {

    private RedisTemplate<String, String> redisTemplate;
    private RoomChatBroadcaster broadcaster;

    @SuppressWarnings("unchecked")
    @BeforeEach
    void setUp() {
        redisTemplate = mock(RedisTemplate.class);
        broadcaster = new RoomChatBroadcaster(redisTemplate, new ObjectMapper());
    }

    @Test
    @DisplayName("[성공] 방 닫힘 이벤트는 그 방의 채널로 발행된다.")
    void 방_닫힘_이벤트는_그_방의_채널로_발행된다() {
        broadcaster.publishRoomClosed(10L);

        verify(redisTemplate).convertAndSend("chat:room:10", "{\"type\":\"closed\"}");
    }

    @Test
    @DisplayName("[성공] 발행에 실패해도 예외를 던지지 않는다 (방 삭제를 되돌리지 않는다).")
    void 발행에_실패해도_예외를_던지지_않는다() {
        doThrow(new IllegalStateException("redis down")).when(redisTemplate).convertAndSend(anyString(), anyString());

        broadcaster.publishRoomClosed(10L);

        verify(redisTemplate).convertAndSend("chat:room:10", "{\"type\":\"closed\"}");
    }
}
