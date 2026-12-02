package com.studypals.studypals.modules.room.application;

import com.studypals.studypals.global.util.LockRedisUtil;
import com.studypals.studypals.modules.room.application.convenience.RoomConvenience;
import com.studypals.studypals.modules.room.domain.Room;
import com.studypals.studypals.modules.room.domain.dao.RoomAccessRepository;
import com.studypals.studypals.modules.room.domain.dao.RoomRepository;
import java.time.LocalDateTime;
import java.util.List;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
@Slf4j
public class RoomCleanupScheduler {

    private static final String CLEANUP_LOCK_KEY = "lock:room:cleanup";
    private static final long CLEANUP_LOCK_LEASE_MS = 50_000L;
    private static final long IDLE_DAYS = 3L;

    private final RoomRepository roomRepository;
    private final RoomAccessRepository roomAccessRepository;

    private final RoomConvenience roomConvenience;
    private final RoomPresenceService roomPresenceService;

    private final LockRedisUtil lockRedisUtil;
    private final RedisTemplate<String, String> redisTemplate;

    public RoomCleanupScheduler(
            final RoomRepository roomRepository,
            final RoomAccessRepository roomAccessRepository,
            final RoomConvenience roomConvenience,
            final RoomPresenceService roomPresenceService,
            final LockRedisUtil lockRedisUtil,
            @Qualifier("stringRedisTemplate") final RedisTemplate<String, String> redisTemplate) {
        this.roomRepository = roomRepository;
        this.roomAccessRepository = roomAccessRepository;
        this.roomConvenience = roomConvenience;
        this.roomPresenceService = roomPresenceService;
        this.lockRedisUtil = lockRedisUtil;
        this.redisTemplate = redisTemplate;
    }

    @Scheduled(fixedDelay = 3_600_000)
    @Transactional
    public void cleanupIdleRooms() {
        final String token = lockRedisUtil.tryLock(CLEANUP_LOCK_KEY, CLEANUP_LOCK_LEASE_MS);
        if (token == null) {
            return;
        }
        try {
            final LocalDateTime threshold = LocalDateTime.now().minusDays(IDLE_DAYS);
            final List<Room> candidates = roomRepository.findAllByLastActiveAtBefore(threshold);
            boolean deleted = false;
            for (final Room room : candidates) {
                if (roomPresenceService.getActiveMemberCount(room.getId()) > 0) {
                    continue;
                }
                roomAccessRepository.deleteAllByRoomId(room.getId());
                roomRepository.delete(room);
                roomConvenience.evictRoomCache(room.getId());
                redisTemplate.delete(RoomPresenceService.PRESENCE_KEY_PREFIX + room.getId());
                redisTemplate.delete(RoomPresenceService.CHAT_KEY_PREFIX + room.getId());
                deleted = true;
                log.info("3일 이상 비어 있던 방 정리 완료: roomId={}", room.getId());
            }
            if (deleted) {
                roomConvenience.evictRoomListCache();
            }
        } finally {
            lockRedisUtil.unlock(CLEANUP_LOCK_KEY, token);
        }
    }
}
