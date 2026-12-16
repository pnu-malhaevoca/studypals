package com.studypals.studypals.room.application.convenience;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.studypals.studypals.global.util.CacheRedisUtil;
import com.studypals.studypals.modules.room.application.RoomChatBroadcaster;
import com.studypals.studypals.modules.room.application.RoomPresenceService;
import com.studypals.studypals.modules.room.application.convenience.RoomConvenience;
import com.studypals.studypals.modules.room.domain.dao.RoomAccessRepository;
import com.studypals.studypals.modules.room.domain.dao.RoomRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

class RoomConvenienceTest {

    private RedisTemplate<String, String> redisTemplate;
    private RoomChatBroadcaster chatBroadcaster;
    private RoomConvenience roomConvenience;

    @SuppressWarnings("unchecked")
    @BeforeEach
    void setUp() {
        redisTemplate = mock(RedisTemplate.class);
        chatBroadcaster = mock(RoomChatBroadcaster.class);
        roomConvenience = new RoomConvenience(
                mock(RoomRepository.class),
                mock(RoomAccessRepository.class),
                mock(CacheRedisUtil.class),
                redisTemplate,
                new ObjectMapper(),
                mock(ApplicationEventPublisher.class),
                chatBroadcaster);
    }

    @AfterEach
    void clearSynchronization() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    @Test
    @DisplayName("[성공] 트랜잭션 밖에서는 접속자와 채팅 스트림을 지우고 바로 방 닫힘을 알린다.")
    void 트랜잭션_밖에서는_바로_지우고_알린다() {
        roomConvenience.deleteRoomRealtimeData(10L);

        verify(redisTemplate).delete(RoomPresenceService.PRESENCE_KEY_PREFIX + 10L);
        verify(redisTemplate).delete(RoomPresenceService.CHAT_KEY_PREFIX + 10L);
        verify(chatBroadcaster).publishRoomClosed(10L);
    }

    @Test
    @DisplayName("[성공] 키 삭제에 실패해도 방 닫힘은 알린다 (연결이 Redis 오류로 남지 않게).")
    void 키_삭제에_실패해도_방_닫힘은_알린다() {
        org.mockito.Mockito.doThrow(new IllegalStateException("redis down"))
                .when(redisTemplate).delete(RoomPresenceService.PRESENCE_KEY_PREFIX + 10L);

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> roomConvenience.deleteRoomRealtimeData(10L))
                .isInstanceOf(IllegalStateException.class);

        verify(chatBroadcaster).publishRoomClosed(10L);
    }

    @Test
    @DisplayName("[성공] 트랜잭션 안에서는 커밋된 뒤에만 지우고 방 닫힘을 알린다 (롤백되면 연결을 끊지 않는다).")
    void 트랜잭션_안에서는_커밋_뒤에만_지우고_알린다() {
        TransactionSynchronizationManager.initSynchronization();

        roomConvenience.deleteRoomRealtimeData(10L);

        verify(chatBroadcaster, never()).publishRoomClosed(10L);
        TransactionSynchronizationManager.getSynchronizations().forEach(TransactionSynchronization::afterCommit);
        verify(redisTemplate).delete(RoomPresenceService.PRESENCE_KEY_PREFIX + 10L);
        verify(chatBroadcaster).publishRoomClosed(10L);
    }
}
