package com.studypals.studypals.modules.room.websocket;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.studypals.studypals.modules.room.application.RoomChatBroadcaster;
import com.studypals.studypals.modules.room.application.RoomChatMetrics;
import com.studypals.studypals.modules.room.application.RoomPresenceService;
import jakarta.annotation.PreDestroy;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Queue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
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

    // 연결마다 보낼 메시지를 쌓아 두는 대기열 상한. 이만큼 쌓이면 못 따라가는 연결로 보고 닫는다.
    private static final int OUTBOX_LIMIT = 200;

    // 클라이언트는 25초마다 ping을 보낸다. 이 시간 동안 아무 메시지가 없으면 죽은 연결로 보고 닫는다.
    private static final long IDLE_LIMIT_MS = 90_000L;

    static final String ATTR_SESSION = "decoratedSession";
    static final String ATTR_ROOM_ID = "roomId";
    static final String ATTR_MEMBER_ID = "memberId";
    static final String ATTR_AFTER = "chatAfter";
    static final String ATTR_OPENED_AT = "openedAt";
    static final String ATTR_LAST_SEEN = "lastSeenAt";
    static final String ATTR_OUTBOX = "outbox";
    static final String ATTR_COUNTED = "counted";

    private final Map<Long, Map<String, WebSocketSession>> rooms = new ConcurrentHashMap<>();
    private final ObjectMapper objectMapper;
    private final RoomWebSocketMetrics metrics;
    private final RoomChatMetrics chatMetrics;
    private final RoomPresenceService presenceService;
    private final Executor executor;

    @Autowired
    public RoomChatSessionRegistry(
            final ObjectMapper objectMapper,
            final RoomWebSocketMetrics metrics,
            final RoomChatMetrics chatMetrics,
            final RoomPresenceService presenceService) {
        this(objectMapper, metrics, chatMetrics, presenceService, Executors.newVirtualThreadPerTaskExecutor());
    }

    RoomChatSessionRegistry(
            final ObjectMapper objectMapper,
            final RoomWebSocketMetrics metrics,
            final RoomChatMetrics chatMetrics,
            final RoomPresenceService presenceService,
            final Executor executor) {
        this.objectMapper = objectMapper;
        this.metrics = metrics;
        this.chatMetrics = chatMetrics;
        this.presenceService = presenceService;
        this.executor = executor;
    }

    @PreDestroy
    void shutdownExecutor() {
        if (executor instanceof ExecutorService service) {
            service.shutdown();
        }
    }

    /** 연결을 방에 등록하고, 이후 모든 전송에 쓸 보호된 세션을 돌려준다. */
    public WebSocketSession register(final Long roomId, final WebSocketSession raw) {
        final WebSocketSession session =
                new ConcurrentWebSocketSessionDecorator(raw, SEND_TIME_LIMIT_MS, SEND_BUFFER_LIMIT_BYTES);
        raw.getAttributes().put(ATTR_SESSION, session);
        raw.getAttributes().put(ATTR_OUTBOX, new Outbox(session));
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

    /** 한 연결에 바로 보낸다 (연결 직후 안내 · 요청에 대한 응답). 실패하면 그 연결을 닫고 false를 돌려준다. */
    public boolean send(final WebSocketSession session, final String type, final String json) {
        try {
            session.sendMessage(new TextMessage(json));
            metrics.messageOut(type, json.getBytes(StandardCharsets.UTF_8).length);
            return true;
        } catch (final IOException | RuntimeException e) {
            log.debug("웹소켓 전송 실패, 연결을 닫는다: sessionId={}", session.getId(), e);
            close(session, CloseStatus.SESSION_NOT_RELIABLE);
            return false;
        }
    }

    /**
     * Pub/Sub으로 받은 이벤트를 종류에 따라 처리한다. 방이 지워졌다는 이벤트면 이 파드에 붙은 그 방의 연결을 닫고,
     * 그 밖의 이벤트(채팅 등)는 {@link #broadcast}로 연결에 보낸다.
     */
    public void dispatch(final Long roomId, final String json) {
        if (RoomChatBroadcaster.EVENT_ROOM_CLOSED.equals(typeOf(json))) {
            closeRoomOnExecutor(roomId, RoomWebSocketMetrics.ROOM_DELETED);
            return;
        }
        broadcast(roomId, json);
    }

    // 구독을 받는 스레드는 하나라서, 응답이 느린 연결을 직접 닫으면(닫기 핸드셰이크가 막힐 수 있다) 그 파드의 모든 방 전달이
    // 같이 멈춘다. 그래서 전송과 마찬가지로 연결마다 별도 스레드에서 닫는다.
    private void closeRoomOnExecutor(final Long roomId, final CloseStatus status) {
        final Map<String, WebSocketSession> sessions = rooms.get(roomId);
        if (sessions != null) {
            sessions.values().forEach(session -> executor.execute(() -> close(session, status)));
        }
    }

    /**
     * Pub/Sub으로 받은 이벤트를 이 파드에 붙은 그 방의 모든 연결에 보낸다.
     * 구독을 받는 스레드는 하나라서, 느린 클라이언트에게 직접 보내면 그 파드의 모든 방 전달이 같이 멈춘다.
     * 그래서 연결마다 대기열에 넣고 별도 스레드가 순서대로 보낸다.
     */
    public void broadcast(final Long roomId, final String json) {
        final Map<String, WebSocketSession> sessions = rooms.get(roomId);
        if (sessions == null || sessions.isEmpty()) {
            return;
        }
        final String type = typeOf(json);
        for (final WebSocketSession session : sessions.values()) {
            final Object outbox = session.getAttributes().get(ATTR_OUTBOX);
            if (outbox instanceof Outbox box) {
                box.enqueue(type, json);
            }
        }
    }

    public int connectionCount() {
        return rooms.values().stream().mapToInt(Map::size).sum();
    }

    /**
     * 30초마다 연결을 점검한다.
     * - 오래 아무 메시지가 없는 연결(알림 없이 사라진 클라이언트)을 닫는다.
     * - 방에서 나간 사람(접속자 목록에 없는 사람)의 연결을 닫는다. 채팅이 몰래 계속 전달되는 것을 막는다.
     */
    @Scheduled(fixedDelay = 30_000L)
    public void sweepSessions() {
        final long now = System.currentTimeMillis();
        rooms.forEach((roomId, sessions) -> {
            for (final WebSocketSession session : sessions.values()) {
                final Object lastSeen = session.getAttributes().get(ATTR_LAST_SEEN);
                if (lastSeen instanceof Long at && now - at > IDLE_LIMIT_MS) {
                    close(session, CloseStatus.POLICY_VIOLATION);
                } else if (!stillInRoom(roomId, session)) {
                    close(session, RoomWebSocketMetrics.LEFT_ROOM);
                }
            }
        });
    }

    private boolean stillInRoom(final Long roomId, final WebSocketSession session) {
        final Object memberId = session.getAttributes().get(ATTR_MEMBER_ID);
        if (!(memberId instanceof Long id)) {
            return true;
        }
        try {
            return presenceService.isMemberActiveInRoom(roomId, id);
        } catch (final RuntimeException e) {
            // Redis 오류로 멀쩡한 연결을 끊지 않는다. 다음 점검에서 다시 본다.
            log.debug("접속 여부 확인 실패: roomId={}", roomId, e);
            return true;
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

    /** 연결 하나의 전송 대기열. 쌓인 순서대로 한 번에 하나의 스레드만 비운다. */
    private final class Outbox {

        private record Pending(String type, String json) {

        }

        private final WebSocketSession session;
        private final Queue<Pending> queue = new ConcurrentLinkedQueue<>();
        private final AtomicInteger size = new AtomicInteger();
        private final AtomicBoolean draining = new AtomicBoolean();

        Outbox(final WebSocketSession session) {
            this.session = session;
        }

        void enqueue(final String type, final String json) {
            if (size.incrementAndGet() > OUTBOX_LIMIT) {
                size.decrementAndGet();
                close(session, CloseStatus.SESSION_NOT_RELIABLE);
                return;
            }
            queue.add(new Pending(type, json));
            scheduleDrain();
        }

        private void scheduleDrain() {
            if (draining.compareAndSet(false, true)) {
                executor.execute(this::drain);
            }
        }

        private void drain() {
            try {
                Pending next;
                while ((next = queue.poll()) != null) {
                    size.decrementAndGet();
                    if (send(session, next.type(), next.json()) && "chat".equals(next.type())) {
                        chatMetrics.recordDelivered(RoomChatMetrics.TRANSPORT_WEBSOCKET, 1);
                    }
                }
            } finally {
                draining.set(false);
            }
            // 비우는 사이에 새로 쌓인 메시지가 있으면 다시 비운다 (깨우기를 놓치지 않게)
            if (!queue.isEmpty()) {
                scheduleDrain();
            }
        }
    }
}
