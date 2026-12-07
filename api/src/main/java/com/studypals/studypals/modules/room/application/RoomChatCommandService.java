package com.studypals.studypals.modules.room.application;

import static com.studypals.studypals.modules.room.exception.RoomExceptionType.CHAT_RATE_LIMITED;
import static com.studypals.studypals.modules.room.exception.RoomExceptionType.INVALID_CHAT_TEXT;
import static com.studypals.studypals.modules.room.exception.RoomExceptionType.NOT_IN_ROOM;

import com.studypals.studypals.global.util.RateLimitRedisUtil;
import com.studypals.studypals.modules.member.application.convenience.MemberConvenience;
import com.studypals.studypals.modules.member.application.dto.response.MemberProfileCache;
import com.studypals.studypals.modules.room.application.dto.request.ChatSendRequest;
import com.studypals.studypals.modules.room.application.dto.response.ChatMessageResponse;
import com.studypals.studypals.modules.room.exception.RoomException;
import com.studypals.studypals.modules.room.exception.RoomExceptionType;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.data.redis.connection.RedisStreamCommands.XAddOptions;
import org.springframework.data.redis.connection.stream.RecordId;
import org.springframework.data.redis.connection.stream.StreamRecords;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.stereotype.Service;

@Service
public class RoomChatCommandService {

    private static final int MAX_CHAT_LENGTH = 200;
    private static final int CHAT_RATE_LIMIT = 5;
    private static final long CHAT_RATE_WINDOW_SECONDS = 10L;
    private static final long STREAM_MAX_LEN = 100L;
    private static final String CHAT_RATE_PREFIX = "rl:chat:";

    private final MemberConvenience memberConvenience;

    private final RoomPresenceService roomPresenceService;
    private final RateLimitRedisUtil rateLimitRedisUtil;
    private final RedisTemplate<String, String> redisTemplate;
    private final RoomChatMetrics chatMetrics;
    private final RoomChatBroadcaster chatBroadcaster;

    public RoomChatCommandService(
            final MemberConvenience memberConvenience,
            final RoomPresenceService roomPresenceService,
            final RateLimitRedisUtil rateLimitRedisUtil,
            @Qualifier("stringRedisTemplate") final RedisTemplate<String, String> redisTemplate,
            final RoomChatMetrics chatMetrics,
            final RoomChatBroadcaster chatBroadcaster) {
        this.memberConvenience = memberConvenience;
        this.roomPresenceService = roomPresenceService;
        this.rateLimitRedisUtil = rateLimitRedisUtil;
        this.redisTemplate = redisTemplate;
        this.chatMetrics = chatMetrics;
        this.chatBroadcaster = chatBroadcaster;
    }

    public ChatMessageResponse sendChat(final Long memberId, final Long roomId, final ChatSendRequest request) {
        return sendChat(memberId, roomId, request, RoomChatMetrics.TRANSPORT_HTTP);
    }

    /** transport: 이 채팅을 어느 경로(HTTP · 웹소켓)로 받았는지. 지표 태그에만 쓴다. */
    public ChatMessageResponse sendChat(
            final Long memberId, final Long roomId, final ChatSendRequest request, final String transport) {
        try {
            final ChatMessageResponse response = send(memberId, roomId, request);
            chatMetrics.recordSent(transport, RoomChatMetrics.RESULT_SUCCESS);
            chatMetrics.recordMessageSize(transport, response.text().getBytes(StandardCharsets.UTF_8).length);
            // 웹소켓으로 듣는 사람에게 실시간으로 전달한다. 폴링으로 듣는 사람은 하트비트가 Stream에서 읽어 간다.
            chatBroadcaster.publishChat(roomId, response);
            return response;
        } catch (final RoomException e) {
            chatMetrics.recordSent(transport, resultOf(e));
            throw e;
        } catch (final RuntimeException e) {
            chatMetrics.recordSent(transport, RoomChatMetrics.RESULT_ERROR);
            throw e;
        }
    }

    private ChatMessageResponse send(final Long memberId, final Long roomId, final ChatSendRequest request) {
        final String text = validateAndTrimText(request.text());
        validateActiveInRoom(roomId, memberId);
        validateChatRateLimit(roomId, memberId);

        final MemberProfileCache profile = memberConvenience.getCachedProfile(memberId);
        final long sentAt = System.currentTimeMillis();
        final String streamKey = RoomPresenceService.CHAT_KEY_PREFIX + roomId;

        final RecordId recordId = redisTemplate.opsForStream().add(
                StreamRecords.string(Map.of(
                        "memberId", String.valueOf(memberId),
                        "name", profile.name(),
                        "text", text,
                        "sentAt", String.valueOf(sentAt)
                )).withStreamKey(streamKey),
                XAddOptions.maxlen(STREAM_MAX_LEN).approximateTrimming(true)
        );

        return new ChatMessageResponse(
                recordId != null ? recordId.getValue() : "",
                memberId,
                profile.name(),
                text,
                sentAt
        );
    }

    private String resultOf(final RoomException e) {
        if (e.exceptionType() == RoomExceptionType.INVALID_CHAT_TEXT) {
            return RoomChatMetrics.RESULT_INVALID_TEXT;
        }
        if (e.exceptionType() == RoomExceptionType.NOT_IN_ROOM) {
            return RoomChatMetrics.RESULT_NOT_IN_ROOM;
        }
        if (e.exceptionType() == RoomExceptionType.CHAT_RATE_LIMITED) {
            return RoomChatMetrics.RESULT_RATE_LIMITED;
        }
        return RoomChatMetrics.RESULT_ERROR;
    }

    private String validateAndTrimText(final String rawText) {
        final String text = rawText == null ? "" : rawText.trim();
        if (text.isEmpty() || text.length() > MAX_CHAT_LENGTH) {
            throw new RoomException(INVALID_CHAT_TEXT);
        }
        return text;
    }

    private void validateActiveInRoom(final Long roomId, final Long memberId) {
        if (!roomPresenceService.isMemberActiveInRoom(roomId, memberId)) {
            throw new RoomException(NOT_IN_ROOM);
        }
    }

    private void validateChatRateLimit(final Long roomId, final Long memberId) {
        if (rateLimitRedisUtil.isRateLimited(
                CHAT_RATE_PREFIX + roomId + ":" + memberId, CHAT_RATE_LIMIT, CHAT_RATE_WINDOW_SECONDS)) {
            throw new RoomException(CHAT_RATE_LIMITED);
        }
    }
}
