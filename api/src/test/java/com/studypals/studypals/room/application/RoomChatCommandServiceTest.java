package com.studypals.studypals.room.application;

import static com.studypals.studypals.modules.room.exception.RoomExceptionType.CHAT_RATE_LIMITED;
import static com.studypals.studypals.modules.room.exception.RoomExceptionType.INVALID_CHAT_TEXT;
import static com.studypals.studypals.modules.room.exception.RoomExceptionType.NOT_IN_ROOM;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import com.studypals.studypals.global.util.RateLimitRedisUtil;
import com.studypals.studypals.modules.member.application.convenience.MemberConvenience;
import com.studypals.studypals.modules.member.application.dto.response.MemberProfileCache;
import com.studypals.studypals.modules.room.application.RoomChatCommandService;
import com.studypals.studypals.modules.room.application.RoomChatBroadcaster;
import com.studypals.studypals.modules.room.application.RoomChatMetrics;
import com.studypals.studypals.modules.room.application.RoomPresenceService;
import com.studypals.studypals.modules.room.application.dto.request.ChatSendRequest;
import com.studypals.studypals.modules.room.application.dto.response.ChatMessageResponse;
import com.studypals.studypals.modules.room.exception.RoomException;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.connection.RedisStreamCommands.XAddOptions;
import org.springframework.data.redis.connection.stream.RecordId;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.core.StreamOperations;

@ExtendWith(MockitoExtension.class)
class RoomChatCommandServiceTest {

    private RoomChatCommandService roomChatCommandService;

    @Mock
    private MemberConvenience memberConvenience;

    @Mock
    private RoomPresenceService roomPresenceService;

    @Mock
    private RateLimitRedisUtil rateLimitRedisUtil;

    @Mock
    private RedisTemplate<String, String> redisTemplate;

    @Mock
    private RoomChatBroadcaster chatBroadcaster;

    @Mock
    private StreamOperations<String, Object, Object> streamOperations;

    private SimpleMeterRegistry meterRegistry;

    @BeforeEach
    void setUp() {
        meterRegistry = new SimpleMeterRegistry();
        roomChatCommandService = new RoomChatCommandService(
                memberConvenience,
                roomPresenceService,
                rateLimitRedisUtil,
                redisTemplate,
                new RoomChatMetrics(meterRegistry),
                chatBroadcaster
        );
    }

    @Test
    @DisplayName("[성공] 방에 입장한 사용자가 채팅을 보내면 Redis Stream에 저장된다.")
    void 방에_입장한_사용자가_채팅을_보내면_Redis_Stream에_저장된다() {
        final Long memberId = 1L;
        final Long roomId = 10L;
        given(roomPresenceService.isMemberActiveInRoom(roomId, memberId)).willReturn(true);
        given(rateLimitRedisUtil.isRateLimited(anyString(), anyLong(), anyLong())).willReturn(false);
        given(memberConvenience.getCachedProfile(memberId))
                .willReturn(new MemberProfileCache(memberId, "테스터", "bear"));
        given(redisTemplate.opsForStream()).willReturn(streamOperations);
        given(streamOperations.add(any(), any(XAddOptions.class))).willReturn(RecordId.of("1700000000000-0"));

        final ChatMessageResponse response = roomChatCommandService.sendChat(
                memberId, roomId, new ChatSendRequest("열공하세요!"));

        assertThat(response.id()).isEqualTo("1700000000000-0");
        assertThat(response.text()).isEqualTo("열공하세요!");
        assertThat(sentCount("success")).isEqualTo(1.0);
        // 저장된 채팅은 웹소켓으로 듣는 사람에게도 전달되도록 발행한다
        verify(chatBroadcaster).publishChat(10L, response);
        // "열공하세요!"는 한글 4자 + 공백 없음 + 느낌표: UTF-8 바이트 수로 잰다
        assertThat(meterRegistry.get("studypals.room.chat.message.size").summary().totalAmount())
                .isEqualTo("열공하세요!".getBytes(java.nio.charset.StandardCharsets.UTF_8).length);
    }

    @Test
    @DisplayName("[실패] 채팅 내용이 비어 있으면 예외가 발생한다.")
    void 채팅_내용이_비어_있으면_예외가_발생한다() {
        assertThatThrownBy(() -> roomChatCommandService.sendChat(1L, 10L, new ChatSendRequest("   ")))
                .isInstanceOf(RoomException.class)
                .hasMessage(INVALID_CHAT_TEXT.errorMessage());
        assertThat(sentCount("invalid_text")).isEqualTo(1.0);
        assertThat(sentCount("success")).isZero();
        verify(chatBroadcaster, never()).publishChat(any(), any());
    }

    @Test
    @DisplayName("[실패] 방에 입장하지 않은 사용자는 채팅을 보낼 수 없다.")
    void 방에_입장하지_않은_사용자는_채팅을_보낼_수_없다() {
        given(roomPresenceService.isMemberActiveInRoom(10L, 1L)).willReturn(false);

        assertThatThrownBy(() -> roomChatCommandService.sendChat(1L, 10L, new ChatSendRequest("안녕하세요")))
                .isInstanceOf(RoomException.class)
                .hasMessage(NOT_IN_ROOM.errorMessage());
        assertThat(sentCount("not_in_room")).isEqualTo(1.0);
    }

    @Test
    @DisplayName("[실패] 채팅 속도 제한을 초과하면 예외가 발생한다.")
    void 채팅_속도_제한을_초과하면_예외가_발생한다() {
        given(roomPresenceService.isMemberActiveInRoom(10L, 1L)).willReturn(true);
        given(rateLimitRedisUtil.isRateLimited(anyString(), anyLong(), anyLong())).willReturn(true);

        assertThatThrownBy(() -> roomChatCommandService.sendChat(1L, 10L, new ChatSendRequest("도배")))
                .isInstanceOf(RoomException.class)
                .hasMessage(CHAT_RATE_LIMITED.errorMessage());
        assertThat(sentCount("rate_limited")).isEqualTo(1.0);
    }

    @Test
    @DisplayName("[성공] 웹소켓으로 받은 채팅은 websocket 태그로 기록된다.")
    void 웹소켓으로_받은_채팅은_websocket_태그로_기록된다() {
        given(roomPresenceService.isMemberActiveInRoom(10L, 1L)).willReturn(true);
        given(rateLimitRedisUtil.isRateLimited(anyString(), anyLong(), anyLong())).willReturn(false);
        given(memberConvenience.getCachedProfile(1L)).willReturn(new MemberProfileCache(1L, "테스터", "bear"));
        given(redisTemplate.opsForStream()).willReturn(streamOperations);
        given(streamOperations.add(any(), any(XAddOptions.class))).willReturn(RecordId.of("1700000000000-1"));

        roomChatCommandService.sendChat(1L, 10L, new ChatSendRequest("안녕"), RoomChatMetrics.TRANSPORT_WEBSOCKET);

        final var counter = meterRegistry.find("studypals.room.chat.sent")
                .tag("transport", "websocket")
                .tag("result", "success")
                .counter();
        assertThat(counter).isNotNull();
        assertThat(counter.count()).isEqualTo(1.0);
        assertThat(sentCount("success")).isZero();
    }

    private double sentCount(final String result) {
        final var counter = meterRegistry.find("studypals.room.chat.sent")
                .tag("transport", "http")
                .tag("result", result)
                .counter();
        return counter == null ? 0.0 : counter.count();
    }
}
