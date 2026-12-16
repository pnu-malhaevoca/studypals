package com.studypals.studypals.modules.room.application.convenience;

import static com.studypals.studypals.modules.room.exception.RoomExceptionType.FORBIDDEN_PRIVATE_ROOM;
import static com.studypals.studypals.modules.room.exception.RoomExceptionType.NOT_FOUND_ROOM;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.studypals.studypals.global.util.CacheEvictEvent;
import com.studypals.studypals.global.util.CacheRedisUtil;
import com.studypals.studypals.modules.room.application.RoomChatBroadcaster;
import com.studypals.studypals.modules.room.application.RoomPresenceService;
import com.studypals.studypals.modules.room.application.dto.response.RoomInfoCache;
import com.studypals.studypals.modules.room.application.dto.response.RoomListCache;
import com.studypals.studypals.modules.room.domain.Room;
import com.studypals.studypals.modules.room.domain.dao.RoomAccessRepository;
import com.studypals.studypals.modules.room.domain.dao.RoomRepository;
import com.studypals.studypals.modules.room.exception.RoomException;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@Service
@Transactional(readOnly = true)
public class RoomConvenience {

    private static final String ROOM_CACHE_PREFIX = "cache:room:";
    private static final String ROOM_ALLOWED_PREFIX = "cache:room:allowed:";
    private static final long ROOM_CACHE_TTL_HOURS = 1L;

    // 방 목록은 5초마다 폴링되므로 그보다 짧게 둔다. 접속자 수는 최대 이만큼 늦게 반영된다.
    private static final String ROOM_LIST_CACHE_KEY = "cache:room:list";
    private static final long ROOM_LIST_CACHE_TTL_SECONDS = 3L;

    private final RoomRepository roomRepository;
    private final RoomAccessRepository roomAccessRepository;

    private final CacheRedisUtil cacheRedisUtil;
    private final RedisTemplate<String, String> stringRedisTemplate;
    private final ObjectMapper objectMapper;
    private final ApplicationEventPublisher eventPublisher;
    private final RoomChatBroadcaster chatBroadcaster;

    public RoomConvenience(
            final RoomRepository roomRepository,
            final RoomAccessRepository roomAccessRepository,
            final CacheRedisUtil cacheRedisUtil,
            @Qualifier("stringRedisTemplate") final RedisTemplate<String, String> stringRedisTemplate,
            final ObjectMapper objectMapper,
            final ApplicationEventPublisher eventPublisher,
            final RoomChatBroadcaster chatBroadcaster) {
        this.roomRepository = roomRepository;
        this.roomAccessRepository = roomAccessRepository;
        this.cacheRedisUtil = cacheRedisUtil;
        this.stringRedisTemplate = stringRedisTemplate;
        this.objectMapper = objectMapper;
        this.eventPublisher = eventPublisher;
        this.chatBroadcaster = chatBroadcaster;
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

    // 방을 지울 때 접속자와 채팅 스트림도 같이 지우고, 그 방의 웹소켓 연결도 닫는다. 커밋 전에 지우면 그사이 다른 접속자의
    // 하트비트가 캐시된 방 정보로 통과해 키를 다시 만들 수 있고, 방이 사라진 뒤에는 정리할 곳이 없어 남게 된다.
    // 연결은 파드마다 따로 붙어 있어 Pub/Sub으로 모든 파드에 알린다. 키 삭제가 실패해도 알림은 보낸다(finally).
    // 알림이 실패해도 접속자 키가 지워졌다면 RoomChatSessionRegistry의 30초 점검이 접속자 목록에 없는 연결을 닫는다.
    public void deleteRoomRealtimeData(final Long roomId) {
        final Runnable delete = () -> {
            try {
                stringRedisTemplate.delete(RoomPresenceService.PRESENCE_KEY_PREFIX + roomId);
                stringRedisTemplate.delete(RoomPresenceService.CHAT_KEY_PREFIX + roomId);
            } finally {
                chatBroadcaster.publishRoomClosed(roomId);
            }
        };
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            delete.run();
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                delete.run();
            }
        });
    }

    // 다른 getCached~와 달리 캐시가 없을 때 목록을 만드는 방법을 받는다. 목록에는 RoomPresenceService의 접속자 수가
    // 필요한데, RoomPresenceService가 이 클래스에 의존하므로 여기서 직접 호출하면 순환 의존이 된다.
    public RoomListCache getCachedRoomList(final Supplier<RoomListCache> roomListLoader) {
        final Object cached = cacheRedisUtil.get(ROOM_LIST_CACHE_KEY);
        if (cached != null) {
            return objectMapper.convertValue(cached, RoomListCache.class);
        }
        final RoomListCache roomList = roomListLoader.get();
        cacheRedisUtil.set(ROOM_LIST_CACHE_KEY, roomList, ROOM_LIST_CACHE_TTL_SECONDS, TimeUnit.SECONDS);
        return roomList;
    }

    // 커밋 전에 지우면 그사이 다른 요청이 커밋 전 목록을 다시 캐시할 수 있어 커밋 후에 지운다.
    public void evictRoomListCache() {
        eventPublisher.publishEvent(new CacheEvictEvent(ROOM_LIST_CACHE_KEY));
    }

    private RoomInfoCache getCachedRoomInfo(final Long roomId) {
        final String key = ROOM_CACHE_PREFIX + roomId;
        final Object cached = cacheRedisUtil.get(key);
        if (cached != null) {
            final RoomInfoCache cachedInfo = objectMapper.convertValue(cached, RoomInfoCache.class);
            // ownerId가 생기기 전에 저장된 캐시는 방장 판정이 틀리므로 없는 것으로 보고 다시 읽는다.
            if (cachedInfo.ownerId() != null) {
                return cachedInfo;
            }
        }
        final Room room = getValidateExistRoom(roomId);
        final RoomInfoCache roomInfo = RoomInfoCache.from(room);
        cacheRedisUtil.set(key, roomInfo, ROOM_CACHE_TTL_HOURS, TimeUnit.HOURS);
        return roomInfo;
    }
}
