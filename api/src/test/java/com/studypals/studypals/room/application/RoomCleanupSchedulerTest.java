package com.studypals.studypals.room.application;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import com.studypals.studypals.global.util.LockRedisUtil;
import com.studypals.studypals.modules.room.application.RoomCleanupScheduler;
import com.studypals.studypals.modules.room.application.RoomPresenceService;
import com.studypals.studypals.modules.room.application.convenience.RoomConvenience;
import com.studypals.studypals.modules.room.domain.Room;
import com.studypals.studypals.modules.room.domain.dao.RoomAccessRepository;
import com.studypals.studypals.modules.room.domain.dao.RoomRepository;
import com.studypals.studypals.room.RoomFixture;
import java.time.LocalDateTime;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.RedisTemplate;

@ExtendWith(MockitoExtension.class)
class RoomCleanupSchedulerTest {

    @InjectMocks
    private RoomCleanupScheduler roomCleanupScheduler;

    @Mock
    private RoomRepository roomRepository;

    @Mock
    private RoomAccessRepository roomAccessRepository;

    @Mock
    private RoomConvenience roomConvenience;

    @Mock
    private RoomPresenceService roomPresenceService;

    @Mock
    private LockRedisUtil lockRedisUtil;

    @Mock
    private RedisTemplate<String, String> redisTemplate;

    @Test
    @DisplayName("[성공] 비어 있는 방을 정리하면 방 목록 캐시를 한 번 지운다.")
    void 비어_있는_방을_정리하면_방_목록_캐시를_한_번_지운다() {
        final Room activeRoom = RoomFixture.createPublicRoom(1L, 1L);
        final Room idleRoom1 = RoomFixture.createPublicRoom(2L, 1L);
        final Room idleRoom2 = RoomFixture.createPublicRoom(3L, 1L);
        given(lockRedisUtil.tryLock(anyString(), anyLong())).willReturn("token");
        given(roomRepository.findAllByLastActiveAtBefore(any(LocalDateTime.class)))
                .willReturn(List.of(activeRoom, idleRoom1, idleRoom2));
        given(roomPresenceService.getActiveMemberCount(1L)).willReturn(1);
        given(roomPresenceService.getActiveMemberCount(2L)).willReturn(0);
        given(roomPresenceService.getActiveMemberCount(3L)).willReturn(0);

        roomCleanupScheduler.cleanupIdleRooms();

        verify(roomRepository, never()).delete(activeRoom);
        verify(roomRepository).delete(idleRoom1);
        verify(roomRepository).delete(idleRoom2);
        verify(roomConvenience, times(1)).evictRoomListCache();
    }

    @Test
    @DisplayName("[성공] 정리한 방이 없으면 방 목록 캐시를 지우지 않는다.")
    void 정리한_방이_없으면_방_목록_캐시를_지우지_않는다() {
        final Room activeRoom = RoomFixture.createPublicRoom(1L, 1L);
        given(lockRedisUtil.tryLock(anyString(), anyLong())).willReturn("token");
        given(roomRepository.findAllByLastActiveAtBefore(any(LocalDateTime.class)))
                .willReturn(List.of(activeRoom));
        given(roomPresenceService.getActiveMemberCount(1L)).willReturn(1);

        roomCleanupScheduler.cleanupIdleRooms();

        verify(roomRepository, never()).delete(any(Room.class));
        verify(roomConvenience, never()).evictRoomListCache();
    }
}
