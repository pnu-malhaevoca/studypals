package com.studypals.studypals.modules.room.websocket;

import com.studypals.studypals.global.security.MemberDetails;
import com.studypals.studypals.modules.room.application.RoomChatTransport;
import com.studypals.studypals.modules.room.application.convenience.RoomConvenience;
import com.studypals.studypals.modules.room.exception.RoomException;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.WebSocketHandler;
import org.springframework.web.socket.server.HandshakeInterceptor;
import org.springframework.web.util.UriComponentsBuilder;

/**
 * 웹소켓 연결 전 검사. 인증은 일반 요청과 같은 쿠키 JWT 필터가 이미 처리했으므로 여기서는 그 결과를 꺼내 쓰고,
 * 방 접근 권한(비공개방 포함)을 확인한다. 연결 주소는 /api/ws/chat?roomId={방 id}&after={마지막으로 받은 채팅 id}.
 */
@Component
public class ChatHandshakeInterceptor implements HandshakeInterceptor {

    private final RoomChatTransport chatTransport;
    private final RoomConvenience roomConvenience;
    private final RoomWebSocketMetrics metrics;

    public ChatHandshakeInterceptor(
            final RoomChatTransport chatTransport,
            final RoomConvenience roomConvenience,
            final RoomWebSocketMetrics metrics) {
        this.chatTransport = chatTransport;
        this.roomConvenience = roomConvenience;
        this.metrics = metrics;
    }

    @Override
    public boolean beforeHandshake(
            final ServerHttpRequest request,
            final ServerHttpResponse response,
            final WebSocketHandler wsHandler,
            final Map<String, Object> attributes) {
        // 전환 스위치가 폴링이면 연결을 받지 않는다 (스위치를 되돌린 뒤 남은 탭이 연결을 붙잡지 못하게).
        if (!chatTransport.isWebSocket()) {
            return reject(response, HttpStatus.SERVICE_UNAVAILABLE, RoomWebSocketMetrics.REASON_DISABLED);
        }
        if (!(request.getPrincipal() instanceof Authentication authentication)
                || !(authentication.getPrincipal() instanceof MemberDetails member)) {
            return reject(response, HttpStatus.UNAUTHORIZED, RoomWebSocketMetrics.REASON_FORBIDDEN);
        }
        final Map<String, String> params =
                UriComponentsBuilder.fromUri(request.getURI()).build().getQueryParams().toSingleValueMap();
        final Long roomId = parseId(params.get("roomId"));
        if (roomId == null) {
            return reject(response, HttpStatus.BAD_REQUEST, RoomWebSocketMetrics.REASON_BAD_REQUEST);
        }
        try {
            roomConvenience.getCachedRoomAndValidateAccess(roomId, member.memberId());
        } catch (final RoomException e) {
            final HttpStatus status = e.exceptionType().httpStatus();
            return reject(response, status, status == HttpStatus.NOT_FOUND
                    ? RoomWebSocketMetrics.REASON_NOT_FOUND
                    : RoomWebSocketMetrics.REASON_FORBIDDEN);
        }
        attributes.put(RoomChatSessionRegistry.ATTR_ROOM_ID, roomId);
        attributes.put(RoomChatSessionRegistry.ATTR_MEMBER_ID, member.memberId());
        attributes.put(RoomChatSessionRegistry.ATTR_AFTER, params.get("after"));
        return true;
    }

    @Override
    public void afterHandshake(
            final ServerHttpRequest request,
            final ServerHttpResponse response,
            final WebSocketHandler wsHandler,
            final Exception exception) {
        // 후처리 없음
    }

    private boolean reject(final ServerHttpResponse response, final HttpStatus status, final String reason) {
        metrics.handshakeRejected(reason);
        response.setStatusCode(status);
        return false;
    }

    private Long parseId(final String raw) {
        try {
            return raw == null ? null : Long.parseLong(raw);
        } catch (final NumberFormatException e) {
            return null;
        }
    }
}
