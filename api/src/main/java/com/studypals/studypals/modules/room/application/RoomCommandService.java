package com.studypals.studypals.modules.room.application;

import static com.studypals.studypals.modules.room.exception.RoomExceptionType.FORBIDDEN_NOT_OWNER;
import static com.studypals.studypals.modules.room.exception.RoomExceptionType.INVALID_MAX_MEMBERS;
import static com.studypals.studypals.modules.room.exception.RoomExceptionType.INVALID_ROOM_NAME;
import static com.studypals.studypals.modules.room.exception.RoomExceptionType.JOIN_CODE_RATE_LIMITED;
import static com.studypals.studypals.modules.room.exception.RoomExceptionType.MAX_BELOW_CURRENT_MEMBERS;
import static com.studypals.studypals.modules.room.exception.RoomExceptionType.NOT_FOUND_ROOM_BY_CODE;

import com.studypals.studypals.global.util.RateLimitRedisUtil;
import com.studypals.studypals.modules.room.application.convenience.RoomConvenience;
import com.studypals.studypals.modules.room.application.dto.request.JoinByCodeRequest;
import com.studypals.studypals.modules.room.application.dto.request.RoomCreateRequest;
import com.studypals.studypals.modules.room.application.dto.request.RoomUpdateRequest;
import com.studypals.studypals.modules.room.application.dto.response.RoomResponse;
import com.studypals.studypals.modules.room.application.dto.response.RoomResponse.RoomItem;
import com.studypals.studypals.modules.room.domain.Room;
import com.studypals.studypals.modules.room.domain.RoomAccess;
import com.studypals.studypals.modules.room.domain.dao.RoomAccessRepository;
import com.studypals.studypals.modules.room.domain.dao.RoomRepository;
import com.studypals.studypals.modules.room.exception.RoomException;
import java.security.SecureRandom;
import java.time.LocalDateTime;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
@Transactional
public class RoomCommandService {

    private static final String CODE_ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";
    private static final Set<Integer> ALLOWED_MAX_MEMBERS = Set.of(4, 6, 8);
    private static final Pattern CODE_PATTERN = Pattern.compile("^[A-Z0-9]{6}$");
    private static final Pattern HAS_ALPHA = Pattern.compile("[A-Z]");
    private static final Pattern HAS_DIGIT = Pattern.compile("\\d");
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final String CODE_RATE_PREFIX = "rl:code:";
    private static final int CODE_RATE_LIMIT = 10;
    private static final long CODE_RATE_WINDOW_SECONDS = 60L;

    private final RoomRepository roomRepository;
    private final RoomAccessRepository roomAccessRepository;

    private final RoomConvenience roomConvenience;
    private final RoomPresenceService roomPresenceService;

    private final RateLimitRedisUtil rateLimitRedisUtil;

    public RoomResponse createRoom(final Long memberId, final RoomCreateRequest request) {
        final String name = validateName(request.name());
        final int maxMembers = validateMaxMembers(request.max());
        final boolean isPrivate = Boolean.TRUE.equals(request.isPrivate());
        final String code = isPrivate ? generateUniqueCode() : null;

        final Room room = roomRepository.save(
                Room.builder()
                        .ownerId(memberId)
                        .name(name)
                        .maxMembers(maxMembers)
                        .isPrivate(isPrivate)
                        .code(code)
                        .lastActiveAt(LocalDateTime.now())
                        .build()
        );
        roomAccessRepository.save(
                RoomAccess.builder()
                        .room(room)
                        .memberId(memberId)
                        .build()
        );
        roomConvenience.cacheRoom(room);
        roomConvenience.addAllowedMemberCache(room.getId(), memberId);
        roomConvenience.evictRoomListCache();

        return new RoomResponse(RoomItem.from(room, memberId));
    }

    public RoomResponse updateRoom(final Long memberId, final Long roomId, final RoomUpdateRequest request) {
        final Room room = getOwnedRoom(memberId, roomId);
        final String name = validateName(request.name());
        final int maxMembers = validateMaxMembers(request.max());
        if (maxMembers < roomPresenceService.getActiveMemberCount(roomId)) {
            throw new RoomException(MAX_BELOW_CURRENT_MEMBERS);
        }

        room.update(name, maxMembers);
        roomConvenience.cacheRoom(room);
        roomConvenience.evictRoomListCache();

        return new RoomResponse(RoomItem.from(room, memberId));
    }

    // 접속 중인 사람이 있어도 지운다. 이후 하트비트는 방을 찾을 수 없다는 응답을 받는다.
    public Map<String, Boolean> deleteRoom(final Long memberId, final Long roomId) {
        final Room room = getOwnedRoom(memberId, roomId);

        roomAccessRepository.deleteAllByRoomId(roomId);
        roomRepository.delete(room);
        roomConvenience.evictRoomCache(roomId);
        roomConvenience.deleteRoomRealtimeData(roomId);
        roomConvenience.evictRoomListCache();

        return Map.of("deleted", true);
    }

    private Room getOwnedRoom(final Long memberId, final Long roomId) {
        final Room room = roomConvenience.getValidateExistRoom(roomId);
        if (!room.isOwner(memberId)) {
            throw new RoomException(FORBIDDEN_NOT_OWNER);
        }
        return room;
    }

    public Map<String, Long> joinByCode(final Long memberId, final JoinByCodeRequest request) {
        validateJoinCodeRateLimit(memberId);
        final String code = normalizeAndValidateCode(request.code());

        final Room room = roomRepository.findByCode(code)
                .orElseThrow(() -> new RoomException(NOT_FOUND_ROOM_BY_CODE));

        if (!roomAccessRepository.existsByRoomIdAndMemberId(room.getId(), memberId)) {
            roomAccessRepository.save(
                    RoomAccess.builder()
                            .room(room)
                            .memberId(memberId)
                            .build()
            );
        }
        roomConvenience.addAllowedMemberCache(room.getId(), memberId);

        return Map.of("roomId", room.getId());
    }

    private void validateJoinCodeRateLimit(final Long memberId) {
        if (rateLimitRedisUtil.isRateLimited(
                CODE_RATE_PREFIX + memberId, CODE_RATE_LIMIT, CODE_RATE_WINDOW_SECONDS)) {
            throw new RoomException(JOIN_CODE_RATE_LIMITED);
        }
    }

    private String normalizeAndValidateCode(final String rawCode) {
        final String code = rawCode == null ? "" : rawCode.trim().toUpperCase(Locale.ROOT);
        if (!CODE_PATTERN.matcher(code).matches()) {
            throw new RoomException(NOT_FOUND_ROOM_BY_CODE);
        }
        return code;
    }

    private String validateName(final String rawName) {
        final String trimmed = rawName == null ? "" : rawName.trim();
        if (trimmed.isEmpty() || trimmed.length() > 20) {
            throw new RoomException(INVALID_ROOM_NAME);
        }
        return trimmed;
    }

    private int validateMaxMembers(final Integer max) {
        if (max == null || !ALLOWED_MAX_MEMBERS.contains(max)) {
            throw new RoomException(INVALID_MAX_MEMBERS);
        }
        return max;
    }

    private String generateUniqueCode() {
        while (true) {
            final StringBuilder sb = new StringBuilder(6);
            for (int i = 0; i < 6; i++) {
                sb.append(CODE_ALPHABET.charAt(RANDOM.nextInt(CODE_ALPHABET.length())));
            }
            final String candidate = sb.toString();
            if (HAS_ALPHA.matcher(candidate).find()
                    && HAS_DIGIT.matcher(candidate).find()
                    && !roomRepository.existsByCode(candidate)) {
                return candidate;
            }
        }
    }
}
