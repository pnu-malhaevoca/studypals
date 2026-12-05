package com.studypals.studypals.modules.room.websocket;

import com.studypals.studypals.global.security.MemberDetails;
import com.studypals.studypals.modules.room.application.RoomChatTransport;
import com.studypals.studypals.modules.room.application.RoomPresenceService;
import com.studypals.studypals.modules.room.application.convenience.RoomConvenience;
import com.studypals.studypals.modules.room.exception.RoomException;
import java.net.URI;
import java.util.Map;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.WebSocketHandler;
import org.springframework.web.socket.server.HandshakeInterceptor;
import org.springframework.web.util.UriComponentsBuilder;

/**
 * 웹소켓 연결 전 검사. 인증은 일반 요청과 같은 쿠키 JWT 필터가 이미 처리했으므로 그 결과를 꺼내 쓰고,
 * 출처 · 방 접근 권한(비공개방 포함) · 방 입장 여부를 확인한다.
 * 연결 주소는 /api/ws/chat?roomId={방 id}&after={마지막으로 받은 채팅 id}.
 */
@Component
public class ChatHandshakeInterceptor implements HandshakeInterceptor {

    private final RoomChatTransport chatTransport;
    private final RoomConvenience roomConvenience;
    private final RoomPresenceService presenceService;
    private final RoomWebSocketMetrics metrics;

    public ChatHandshakeInterceptor(
            final RoomChatTransport chatTransport,
            final RoomConvenience roomConvenience,
            final RoomPresenceService presenceService,
            final RoomWebSocketMetrics metrics) {
        this.chatTransport = chatTransport;
        this.roomConvenience = roomConvenience;
        this.presenceService = presenceService;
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
        if (!isAllowedOrigin(request)) {
            return reject(response, HttpStatus.FORBIDDEN, RoomWebSocketMetrics.REASON_BAD_ORIGIN);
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
        // 접속자 목록에 없는 사람(방에 들어오지 않았거나 나간 사람)이 채팅을 몰래 듣지 못하게 한다.
        // 클라이언트는 첫 하트비트로 입장한 뒤에 연결하고, 연결이 끊겼다 붙을 때도 하트비트가 입장 상태를 유지한다.
        if (!presenceService.isMemberActiveInRoom(roomId, member.memberId())) {
            return reject(response, HttpStatus.FORBIDDEN, RoomWebSocketMetrics.REASON_NOT_IN_ROOM);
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

    /**
     * 브라우저가 보낸 Origin의 호스트가 요청의 Host와 같을 때만 연결한다 (프록시가 Host를 그대로 넘긴다).
     * 쿠키는 SameSite=Lax지만 같은 사이트의 다른 호스트(같은 클러스터 도메인의 다른 팀 페이지)에서는 쿠키가 실려
     * 연결이 되므로, 호스트가 다르면 막는다. Origin이 없는 요청은 브라우저가 아니라서(쿠키를 자동으로 싣지 않는다) 허용한다.
     */
    static boolean isAllowedOrigin(final ServerHttpRequest request) {
        final String origin = request.getHeaders().getOrigin();
        if (origin == null) {
            return true;
        }
        try {
            final String originHost = URI.create(origin).getHost();
            final String host = request.getHeaders().getFirst(HttpHeaders.HOST);
            return originHost != null && host != null && originHost.equalsIgnoreCase(hostOnly(host));
        } catch (final IllegalArgumentException e) {
            return false;
        }
    }

    private static String hostOnly(final String hostHeader) {
        final int colon = hostHeader.lastIndexOf(':');
        return colon > 0 && hostHeader.indexOf(']') < colon ? hostHeader.substring(0, colon) : hostHeader;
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
