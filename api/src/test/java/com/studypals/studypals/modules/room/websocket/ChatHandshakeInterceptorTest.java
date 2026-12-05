package com.studypals.studypals.modules.room.websocket;

import static com.studypals.studypals.modules.room.exception.RoomExceptionType.FORBIDDEN_PRIVATE_ROOM;
import static com.studypals.studypals.modules.room.exception.RoomExceptionType.NOT_FOUND_ROOM;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.studypals.studypals.global.security.MemberDetails;
import com.studypals.studypals.modules.room.application.RoomChatTransport;
import com.studypals.studypals.modules.room.application.convenience.RoomConvenience;
import com.studypals.studypals.modules.room.exception.RoomException;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.server.ServletServerHttpRequest;
import org.springframework.http.server.ServletServerHttpResponse;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;

class ChatHandshakeInterceptorTest {

    private SimpleMeterRegistry meterRegistry;
    private RoomChatTransport chatTransport;
    private RoomConvenience roomConvenience;
    private ChatHandshakeInterceptor interceptor;

    private MockHttpServletRequest servletRequest;
    private MockHttpServletResponse servletResponse;
    private final Map<String, Object> attributes = new HashMap<>();

    @BeforeEach
    void setUp() {
        meterRegistry = new SimpleMeterRegistry();
        chatTransport = mock(RoomChatTransport.class);
        roomConvenience = mock(RoomConvenience.class);
        interceptor = new ChatHandshakeInterceptor(chatTransport, roomConvenience, new RoomWebSocketMetrics(meterRegistry));
        when(chatTransport.isWebSocket()).thenReturn(true);

        servletRequest = new MockHttpServletRequest("GET", "/api/ws/chat");
        servletResponse = new MockHttpServletResponse();
        final MemberDetails member = new MemberDetails(1L, "테스터", "", List.of("ROLE_USER"));
        servletRequest.setUserPrincipal(new UsernamePasswordAuthenticationToken(member, null, member.getAuthorities()));
    }

    private boolean handshake() {
        return interceptor.beforeHandshake(
                new ServletServerHttpRequest(servletRequest),
                new ServletServerHttpResponse(servletResponse),
                null,
                attributes);
    }

    private double rejected(final String reason) {
        final var counter = meterRegistry.find("studypals.room.chat.ws.handshake.rejected").tag("reason", reason).counter();
        return counter == null ? 0.0 : counter.count();
    }

    @Test
    @DisplayName("[성공] 접근할 수 있는 방이면 연결하고 방 · 회원 · 이어받을 위치를 담는다.")
    void 접근할_수_있는_방이면_연결한다() {
        servletRequest.setQueryString("roomId=10&after=5-0");

        assertThat(handshake()).isTrue();

        assertThat(attributes)
                .containsEntry(RoomChatSessionRegistry.ATTR_ROOM_ID, 10L)
                .containsEntry(RoomChatSessionRegistry.ATTR_MEMBER_ID, 1L)
                .containsEntry(RoomChatSessionRegistry.ATTR_AFTER, "5-0");
    }

    @Test
    @DisplayName("[실패] 전환 스위치가 폴링이면 연결을 받지 않는다.")
    void 전환_스위치가_폴링이면_연결을_받지_않는다() {
        when(chatTransport.isWebSocket()).thenReturn(false);
        servletRequest.setQueryString("roomId=10");

        assertThat(handshake()).isFalse();
        assertThat(servletResponse.getStatus()).isEqualTo(503);
        assertThat(rejected("disabled")).isEqualTo(1.0);
    }

    @Test
    @DisplayName("[실패] 로그인하지 않았으면 연결을 거절한다.")
    void 로그인하지_않았으면_연결을_거절한다() {
        servletRequest.setUserPrincipal(null);
        servletRequest.setQueryString("roomId=10");

        assertThat(handshake()).isFalse();
        assertThat(servletResponse.getStatus()).isEqualTo(401);
    }

    @Test
    @DisplayName("[실패] 방 id가 없거나 숫자가 아니면 거절한다.")
    void 방_id가_잘못되면_거절한다() {
        servletRequest.setQueryString("roomId=abc");

        assertThat(handshake()).isFalse();
        assertThat(servletResponse.getStatus()).isEqualTo(400);
        assertThat(rejected("bad_request")).isEqualTo(1.0);
    }

    @Test
    @DisplayName("[실패] 없는 방이면 404, 접근 권한이 없는 비공개방이면 403으로 거절한다.")
    void 없는_방이거나_접근_권한이_없으면_거절한다() {
        servletRequest.setQueryString("roomId=10");
        given(roomConvenience.getCachedRoomAndValidateAccess(10L, 1L)).willThrow(new RoomException(NOT_FOUND_ROOM));
        assertThat(handshake()).isFalse();
        assertThat(servletResponse.getStatus()).isEqualTo(404);

        // 이미 예외를 던지도록 정한 mock이라 given(...)으로 다시 정하면 그 호출에서 예외가 난다
        willThrow(new RoomException(FORBIDDEN_PRIVATE_ROOM))
                .given(roomConvenience).getCachedRoomAndValidateAccess(10L, 1L);
        final MockHttpServletResponse second = new MockHttpServletResponse();
        assertThat(interceptor.beforeHandshake(
                new ServletServerHttpRequest(servletRequest), new ServletServerHttpResponse(second), null, attributes))
                .isFalse();
        assertThat(second.getStatus()).isEqualTo(403);
    }
}
