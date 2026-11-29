package com.studypals.studypals.modules.room.application.convenience;

import static com.studypals.studypals.modules.room.exception.RoomExceptionType.FORBIDDEN_PRIVATE_ROOM;
import static com.studypals.studypals.modules.room.exception.RoomExceptionType.NOT_FOUND_ROOM;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.studypals.studypals.global.util.CacheEvictEvent;
import com.studypals.studypals.global.util.CacheRedisUtil;
import com.studypals.studypals.modules.room.application.dto.response.RoomInfoCache;
import com.studypals.studypals.modules.room.domain.Room;
import com.studypals.studypals.modules.room.domain.dao.RoomAccessRepository;
import com.studypals.studypals.modules.room.domain.dao.RoomRepository;
import com.studypals.studypals.modules.room.exception.RoomException;
import java.util.concurrent.TimeUnit;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional(readOnly = true)
public class RoomConvenience {

    private static final String ROOM_CACHE_PREFIX = "cache:room:";
    private static final String ROOM_ALLOWED_PREFIX = "cache:room:allowed:";
    private static final long ROOM_CACHE_TTL_HOURS = 1L;

    private final RoomRepository roomRepository;
    private final RoomAccessRepository roomAccessRepository;

    private final CacheRedisUtil cacheRedisUtil;
    private final RedisTemplate<String, String> stringRedisTemplate;
    private final ObjectMapper objectMapper;
    private final ApplicationEventPublisher eventPublisher;

    public RoomConvenience(
            final RoomRepository roomRepository,
            final RoomAccessRepository roomAccessRepository,
            final CacheRedisUtil cacheRedisUtil,
            @Qualifier("stringRedisTemplate") final RedisTemplate<String, String> stringRedisTemplate,
            final ObjectMapper objectMapper,
            final ApplicationEventPublisher eventPublisher) {
        this.roomRepository = roomRepository;
        this.roomAccessRepository = roomAccessRepository;
        this.cacheRedisUtil = cacheRedisUtil;
        this.stringRedisTemplate = stringRedisTemplate;
        this.objectMapper = objectMapper;
        this.eventPublisher = eventPublisher;
    }

    public Room getValidateExistRoom(final Long roomId) {
        return roomRepository.findById(roomId)
                .orElseThrow(() -> new RoomException(NOT_FOUND_ROOM));
    }

    public RoomInfoCache getCachedRoomAndValidateAccess(final Long roomId, final Long memberId) {
        final RoomInfoCache roomInfo = getCachedRoomInfo(roomId);
        if (roomInfo.isPrivate()) {
            final String allowedKey = ROOM_ALLOWED_PREFIX + roomId;
            final Boolean cachedAllowed = stringRedisTemplate.opsForSet()
                    .isMember(allowedKey, String.valueOf(memberId));
            if (!Boolean.TRUE.equals(cachedAllowed)) {
                if (!roomAccessRepository.existsByRoomIdAndMemberId(roomId, memberId)) {
                    throw new RoomException(FORBIDDEN_PRIVATE_ROOM);
                }
                addAllowedMemberCache(roomId, memberId);
            }
        }
        return roomInfo;
    }

    public void cacheRoom(final Room room) {
        cacheRedisUtil.set(
                ROOM_CACHE_PREFIX + room.getId(),
                RoomInfoCache.from(room),
                ROOM_CACHE_TTL_HOURS,
                TimeUnit.HOURS
        );
    }

    public void addAllowedMemberCache(final Long roomId, final Long memberId) {
        final String key = ROOM_ALLOWED_PREFIX + roomId;
        stringRedisTemplate.opsForSet().add(key, String.valueOf(memberId));
        stringRedisTemplate.expire(key, ROOM_CACHE_TTL_HOURS, TimeUnit.HOURS);
    }

    public void evictRoomCache(final Long roomId) {
        eventPublisher.publishEvent(new CacheEvictEvent(ROOM_CACHE_PREFIX + roomId));
        stringRedisTemplate.delete(ROOM_ALLOWED_PREFIX + roomId);
    }

    private RoomInfoCache getCachedRoomInfo(final Long roomId) {
        final String key = ROOM_CACHE_PREFIX + roomId;
        final Object cached = cacheRedisUtil.get(key);
        if (cached != null) {
            return objectMapper.convertValue(cached, RoomInfoCache.class);
        }
        final Room room = getValidateExistRoom(roomId);
        final RoomInfoCache roomInfo = RoomInfoCache.from(room);
        cacheRedisUtil.set(key, roomInfo, ROOM_CACHE_TTL_HOURS, TimeUnit.HOURS);
        return roomInfo;
    }
}
