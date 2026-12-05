package com.studypals.studypals.modules.room.websocket;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.studypals.studypals.modules.room.application.RoomChatMetrics;
import java.io.IOException;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.ConcurrentWebSocketSessionDecorator;

/** 이 파드에 붙은 채팅 웹소켓 연결을 방별로 들고 있다가, Pub/Sub으로 받은 이벤트를 그 방의 연결에 전달한다. */
@Component
public class RoomChatSessionRegistry {

    private static final Logger log = LoggerFactory.getLogger(RoomChatSessionRegistry.class);

    // 느린 수신자 하나가 다른 연결의 전달을 막지 않도록 전송 시간과 버퍼를 제한한다.
    private static final int SEND_TIME_LIMIT_MS = 5_000;
    private static final int SEND_BUFFER_LIMIT_BYTES = 64 * 1024;

    // 클라이언트는 25초마다 ping을 보낸다. 이 시간 동안 아무 메시지가 없으면 죽은 연결로 보고 닫는다.
    private static final long IDLE_LIMIT_MS = 90_000L;

    static final String ATTR_SESSION = "decoratedSession";
    static final String ATTR_ROOM_ID = "roomId";
    static final String ATTR_MEMBER_ID = "memberId";
    static final String ATTR_AFTER = "chatAfter";
    static final String ATTR_OPENED_AT = "openedAt";
    static final String ATTR_LAST_SEEN = "lastSeenAt";

    private final Map<Long, Map<String, WebSocketSession>> rooms = new ConcurrentHashMap<>();
    private final ObjectMapper objectMapper;
    private final RoomWebSocketMetrics metrics;
    private final RoomChatMetrics chatMetrics;

    public RoomChatSessionRegistry(
            final ObjectMapper objectMapper,
            final RoomWebSocketMetrics metrics,
            final RoomChatMetrics chatMetrics) {
        this.objectMapper = objectMapper;
        this.metrics = metrics;
        this.chatMetrics = chatMetrics;
    }

    /** 연결을 방에 등록하고, 이후 모든 전송에 쓸 보호된 세션을 돌려준다. */
    public WebSocketSession register(final Long roomId, final WebSocketSession raw) {
        final WebSocketSession session =
                new ConcurrentWebSocketSessionDecorator(raw, SEND_TIME_LIMIT_MS, SEND_BUFFER_LIMIT_BYTES);
        raw.getAttributes().put(ATTR_SESSION, session);
        raw.getAttributes().put(ATTR_OPENED_AT, System.currentTimeMillis());
        touch(raw);
        rooms.computeIfAbsent(roomId, key -> new ConcurrentHashMap<>()).put(raw.getId(), session);
        return session;
    }

    public void unregister(final Long roomId, final WebSocketSession raw) {
        final Map<String, WebSocketSession> sessions = rooms.get(roomId);
        if (sessions == null) {
            return;
        }
        sessions.remove(raw.getId());
        if (sessions.isEmpty()) {
            rooms.remove(roomId, sessions);
        }
    }

    public void touch(final WebSocketSession raw) {
        raw.getAttributes().put(ATTR_LAST_SEEN, System.currentTimeMillis());
    }

    /** 한 연결에 보낸다. 실패하면 그 연결을 닫고 false를 돌려준다. */
    public boolean send(final WebSocketSession session, final String type, final String json) {
        try {
            session.sendMessage(new TextMessage(json));
            metrics.messageOut(type, json.getBytes(java.nio.charset.StandardCharsets.UTF_8).length);
            return true;
        } catch (final IOException | RuntimeException e) {
            log.debug("웹소켓 전송 실패, 연결을 닫는다: sessionId={}", session.getId(), e);
            close(session, CloseStatus.SESSION_NOT_RELIABLE);
            return false;
        }
    }

    /** Pub/Sub으로 받은 이벤트를 이 파드에 붙은 그 방의 모든 연결에 보낸다. */
    public void broadcast(final Long roomId, final String json) {
        final Map<String, WebSocketSession> sessions = rooms.get(roomId);
        if (sessions == null || sessions.isEmpty()) {
            return;
        }
        final String type = typeOf(json);
        int delivered = 0;
        for (final WebSocketSession session : sessions.values()) {
            if (send(session, type, json)) {
                delivered++;
            }
        }
        if ("chat".equals(type)) {
            chatMetrics.recordDelivered(RoomChatMetrics.TRANSPORT_WEBSOCKET, delivered);
        }
    }

    public int connectionCount() {
        return rooms.values().stream().mapToInt(Map::size).sum();
    }

    /** 오래 아무 메시지가 없는 연결(네트워크가 끊겨 알림 없이 사라진 클라이언트)을 정리한다. */
    @Scheduled(fixedDelay = 30_000L)
    public void closeIdleSessions() {
        final long now = System.currentTimeMillis();
        for (final Map<String, WebSocketSession> sessions : rooms.values()) {
            for (final WebSocketSession session : sessions.values()) {
                final Object lastSeen = session.getAttributes().get(ATTR_LAST_SEEN);
                if (lastSeen instanceof Long at && now - at > IDLE_LIMIT_MS) {
                    close(session, CloseStatus.POLICY_VIOLATION);
                }
            }
        }
    }

    /**
     * 파드가 종료되기 시작하면 연결을 먼저 닫아 클라이언트가 다른 파드로 재연결하게 한다.
     * 웹소켓은 오래 사는 연결이라 nginx의 짧은 연결 수명(keepalive_time)으로는 정리되지 않는다.
     */
    @EventListener(ContextClosedEvent.class)
    public void closeAllOnShutdown() {
        rooms.values().forEach(sessions -> sessions.values()
                .forEach(session -> close(session, CloseStatus.SERVICE_RESTARTED)));
    }

    /** 방의 모든 연결을 닫는다. */
    public void closeRoom(final Long roomId, final CloseStatus status) {
        final Map<String, WebSocketSession> sessions = rooms.get(roomId);
        if (sessions != null) {
            sessions.values().forEach(session -> close(session, status));
        }
    }

    private void close(final WebSocketSession session, final CloseStatus status) {
        try {
            session.close(status);
        } catch (final IOException | RuntimeException e) {
            log.debug("웹소켓 닫기 실패: sessionId={}", session.getId(), e);
        }
    }

    private String typeOf(final String json) {
        try {
            return objectMapper.readTree(json).path("type").asText("unknown");
        } catch (final IOException e) {
            return "unknown";
        }
    }
}
