package com.studypals.studypals.modules.room.websocket;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.studypals.studypals.modules.room.application.RoomChatCommandService;
import com.studypals.studypals.modules.room.application.RoomChatMetrics;
import com.studypals.studypals.modules.room.application.RoomPresenceService;
import com.studypals.studypals.modules.room.application.dto.request.ChatSendRequest;
import com.studypals.studypals.modules.room.application.dto.response.ChatMessageResponse;
import com.studypals.studypals.modules.room.exception.RoomException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.TextWebSocketHandler;

/**
 * 방 채팅 웹소켓. 클라이언트가 보내는 메시지: {"type":"chat","text":"..."} · {"type":"ping"}.
 * 서버가 보내는 메시지: ready · chats(연결 직후 놓친 채팅) · chat(실시간) · ack(내 채팅이 저장됨) · pong · error.
 * 채팅 저장 · 검증(입장 여부 · 속도 제한)은 HTTP 전송과 같은 서비스를 쓴다. 저장되면 서비스가 Pub/Sub으로
 * 발행하고, 이 파드를 포함한 모든 파드의 구독자가 그 방의 연결에 전달한다 (보낸 사람도 같은 경로로 받는다).
 */
@Component
public class ChatWebSocketHandler extends TextWebSocketHandler {

    private static final Logger log = LoggerFactory.getLogger(ChatWebSocketHandler.class);

    // 채팅은 200자 제한이라 이보다 큰 메시지는 받지 않는다.
    private static final int MAX_MESSAGE_BYTES = 4 * 1024;

    private static final Set<String> KNOWN_TYPES = Set.of("chat", "ping");

    private final RoomChatSessionRegistry registry;
    private final RoomChatCommandService chatCommandService;
    private final RoomPresenceService presenceService;
    private final RoomWebSocketMetrics metrics;
    private final RoomChatMetrics chatMetrics;
    private final ObjectMapper objectMapper;

    public ChatWebSocketHandler(
            final RoomChatSessionRegistry registry,
            final RoomChatCommandService chatCommandService,
            final RoomPresenceService presenceService,
            final RoomWebSocketMetrics metrics,
            final RoomChatMetrics chatMetrics,
            final ObjectMapper objectMapper) {
        this.registry = registry;
        this.chatCommandService = chatCommandService;
        this.presenceService = presenceService;
        this.metrics = metrics;
        this.chatMetrics = chatMetrics;
        this.objectMapper = objectMapper;
    }

    @Override
    public void afterConnectionEstablished(final WebSocketSession raw) {
        // 연결 수는 가장 먼저 센다. 아래에서 예외가 나도 afterConnectionClosed가 불려 한 번만 줄어든다.
        raw.getAttributes().put(RoomChatSessionRegistry.ATTR_COUNTED, true);
        metrics.opened();
        raw.setTextMessageSizeLimit(MAX_MESSAGE_BYTES);
        final Long roomId = roomIdOf(raw);
        final WebSocketSession session = registry.register(roomId, raw);

        registry.send(session, "ready", json(Map.of("type", "ready")));
        // 끊겨 있던 사이 Pub/Sub으로 놓친 채팅은 Stream에서 이어받는다.
        final String after = (String) raw.getAttributes().get(RoomChatSessionRegistry.ATTR_AFTER);
        final List<ChatMessageResponse> missed = presenceService.readChatsAfter(roomId, after);
        if (!missed.isEmpty()
                && registry.send(session, "chats", json(Map.of("type", "chats", "chats", missed)))) {
            chatMetrics.recordDelivered(RoomChatMetrics.TRANSPORT_WEBSOCKET, missed.size());
        }
    }

    @Override
    protected void handleTextMessage(final WebSocketSession raw, final TextMessage message) {
        registry.touch(raw);
        final WebSocketSession session = decorated(raw);
        final ClientMessage client = parse(message.getPayload());
        final String type = client == null || client.type() == null ? "unknown" : client.type();
        // 클라이언트가 보낸 값을 그대로 지표 태그로 쓰면 임의의 type으로 지표가 무한히 늘어나므로 알려진 것만 쓴다.
        final String metricType = KNOWN_TYPES.contains(type) ? type : "unknown";
        metrics.messageIn(metricType, message.getPayload().getBytes(StandardCharsets.UTF_8).length);

        switch (type) {
            case "ping" -> registry.send(session, "pong", json(Map.of("type", "pong")));
            case "chat" -> sendChat(raw, session, client.text());
            default -> registry.send(session, "error",
                    errorJson("BAD_REQUEST", "알 수 없는 메시지예요"));
        }
    }

    @Override
    public void afterConnectionClosed(final WebSocketSession raw, final CloseStatus status) {
        if (roomIdOf(raw) != null) {
            registry.unregister(roomIdOf(raw), raw);
        }
        if (!Boolean.TRUE.equals(raw.getAttributes().get(RoomChatSessionRegistry.ATTR_COUNTED))) {
            return;   // 연결 수에 잡히지 않은 연결
        }
        final Object openedAt = raw.getAttributes().get(RoomChatSessionRegistry.ATTR_OPENED_AT);
        final Duration lifetime = openedAt instanceof Long at
                ? Duration.ofMillis(System.currentTimeMillis() - at)
                : Duration.ZERO;
        metrics.closed(RoomWebSocketMetrics.reasonOf(status), lifetime);
    }

    @Override
    public void handleTransportError(final WebSocketSession raw, final Throwable exception) {
        log.debug("웹소켓 전송 오류: sessionId={}", raw.getId(), exception);
        try {
            raw.close(CloseStatus.SERVER_ERROR);
        } catch (final IOException | RuntimeException e) {
            log.debug("웹소켓 닫기 실패: sessionId={}", raw.getId(), e);
        }
    }

    private void sendChat(final WebSocketSession raw, final WebSocketSession session, final String text) {
        final Long memberId = (Long) raw.getAttributes().get(RoomChatSessionRegistry.ATTR_MEMBER_ID);
        try {
            chatCommandService.sendChat(
                    memberId, roomIdOf(raw), new ChatSendRequest(text), RoomChatMetrics.TRANSPORT_WEBSOCKET);
            // 보낸 사람에게 저장됐다고 알린다. 클라이언트는 이 응답을 받은 뒤에야 입력창을 비운다.
            registry.send(session, "ack", json(Map.of("type", "ack")));
        } catch (final RoomException e) {
            final String code = e.exceptionType() instanceof Enum<?> type ? type.name() : "ERROR";
            registry.send(session, "error", errorJson(code, e.getMessage()));
        } catch (final RuntimeException e) {
            // Redis 오류 등으로 연결이 끊기지 않게 하고, 보낸 사람에게 실패를 알려 글을 다시 보낼 수 있게 한다.
            log.warn("채팅 처리 실패: memberId={}", memberId, e);
            registry.send(session, "error", errorJson("SERVER_ERROR", "채팅을 보내지 못했어요. 잠시 후 다시 시도해 주세요"));
        }
    }

    private ClientMessage parse(final String payload) {
        try {
            return objectMapper.readValue(payload, ClientMessage.class);
        } catch (final IOException e) {
            return null;
        }
    }

    private WebSocketSession decorated(final WebSocketSession raw) {
        return (WebSocketSession) raw.getAttributes().getOrDefault(RoomChatSessionRegistry.ATTR_SESSION, raw);
    }

    private Long roomIdOf(final WebSocketSession raw) {
        return (Long) raw.getAttributes().get(RoomChatSessionRegistry.ATTR_ROOM_ID);
    }

    private String errorJson(final String code, final String message) {
        return json(Map.of("type", "error", "code", code, "message", message == null ? "" : message));
    }

    private String json(final Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (final IOException e) {
            throw new IllegalStateException("웹소켓 메시지 직렬화 실패", e);
        }
    }

    record ClientMessage(String type, String text) {

    }
}
