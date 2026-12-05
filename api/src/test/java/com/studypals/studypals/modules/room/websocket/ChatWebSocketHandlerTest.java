package com.studypals.studypals.modules.room.websocket;

import static com.studypals.studypals.modules.room.exception.RoomExceptionType.NOT_IN_ROOM;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.studypals.studypals.modules.room.application.RoomChatCommandService;
import com.studypals.studypals.modules.room.application.RoomChatMetrics;
import com.studypals.studypals.modules.room.application.RoomPresenceService;
import com.studypals.studypals.modules.room.application.dto.request.ChatSendRequest;
import com.studypals.studypals.modules.room.application.dto.response.ChatMessageResponse;
import com.studypals.studypals.modules.room.exception.RoomException;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.io.IOException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;

class ChatWebSocketHandlerTest {

    private static final Long ROOM_ID = 10L;
    private static final Long MEMBER_ID = 1L;

    private final ObjectMapper objectMapper = new ObjectMapper();

    private SimpleMeterRegistry meterRegistry;
    private RoomChatSessionRegistry registry;
    private RoomChatCommandService chatCommandService;
    private RoomPresenceService presenceService;
    private ChatWebSocketHandler handler;
    private WebSocketSession raw;

    @BeforeEach
    void setUp() {
        meterRegistry = new SimpleMeterRegistry();
        final RoomChatMetrics chatMetrics = new RoomChatMetrics(meterRegistry);
        final RoomWebSocketMetrics metrics = new RoomWebSocketMetrics(meterRegistry);
        chatCommandService = mock(RoomChatCommandService.class);
        presenceService = mock(RoomPresenceService.class);
        registry = new RoomChatSessionRegistry(objectMapper, metrics, chatMetrics, presenceService, Runnable::run);
        handler = new ChatWebSocketHandler(
                registry, chatCommandService, presenceService, metrics, chatMetrics, objectMapper);

        raw = mock(WebSocketSession.class);
        final Map<String, Object> attributes = new HashMap<>();
        attributes.put(RoomChatSessionRegistry.ATTR_ROOM_ID, ROOM_ID);
        attributes.put(RoomChatSessionRegistry.ATTR_MEMBER_ID, MEMBER_ID);
        when(raw.getId()).thenReturn("s1");
        when(raw.getAttributes()).thenReturn(attributes);
        when(raw.isOpen()).thenReturn(true);
    }

    private List<String> sentPayloads() throws IOException {
        final ArgumentCaptor<TextMessage> captor = ArgumentCaptor.forClass(TextMessage.class);
        verify(raw, org.mockito.Mockito.atLeast(0)).sendMessage(captor.capture());
        return captor.getAllValues().stream().map(TextMessage::getPayload).toList();
    }

    @Test
    @DisplayName("[성공] 연결되면 ready를 보내고 놓친 채팅을 이어서 보낸다.")
    void 연결되면_ready를_보내고_놓친_채팅을_이어서_보낸다() throws IOException {
        raw.getAttributes().put(RoomChatSessionRegistry.ATTR_AFTER, "1-0");
        given(presenceService.readChatsAfter(ROOM_ID, "1-0"))
                .willReturn(List.of(new ChatMessageResponse("2-0", 2L, "친구", "안녕", 1L)));

        handler.afterConnectionEstablished(raw);

        final List<String> payloads = sentPayloads();
        assertThat(payloads).hasSize(2);
        assertThat(payloads.get(0)).contains("\"type\":\"ready\"");
        assertThat(payloads.get(1)).contains("\"type\":\"chats\"").contains("\"id\":\"2-0\"");
        assertThat(registry.connectionCount()).isEqualTo(1);
        assertThat(meterRegistry.get("studypals.room.chat.ws.connections").gauge().value()).isEqualTo(1.0);
    }

    @Test
    @DisplayName("[성공] ping에는 pong으로 답한다.")
    void ping에는_pong으로_답한다() throws IOException {
        handler.afterConnectionEstablished(raw);

        handler.handleTextMessage(raw, new TextMessage("{\"type\":\"ping\"}"));

        assertThat(sentPayloads()).anyMatch(p -> p.contains("\"type\":\"pong\""));
    }

    @Test
    @DisplayName("[성공] chat 메시지는 웹소켓 경로로 채팅 서비스에 전달된다.")
    void chat_메시지는_웹소켓_경로로_채팅_서비스에_전달된다() {
        handler.afterConnectionEstablished(raw);

        handler.handleTextMessage(raw, new TextMessage("{\"type\":\"chat\",\"text\":\"열공\"}"));

        verify(chatCommandService).sendChat(
                eq(MEMBER_ID), eq(ROOM_ID), eq(new ChatSendRequest("열공")), eq(RoomChatMetrics.TRANSPORT_WEBSOCKET));
    }

    @Test
    @DisplayName("[성공] 채팅이 저장되면 보낸 사람에게 ack를 보낸다.")
    void 채팅이_저장되면_보낸_사람에게_ack를_보낸다() throws IOException {
        handler.afterConnectionEstablished(raw);

        handler.handleTextMessage(raw, new TextMessage("{\"type\":\"chat\",\"text\":\"열공\"}"));

        assertThat(sentPayloads()).anyMatch(p -> p.contains("\"type\":\"ack\""));
    }

    @Test
    @DisplayName("[실패] Redis 오류 같은 예상 밖 오류가 나도 연결을 끊지 않고 error를 보낸다.")
    void 예상_밖_오류가_나도_연결을_끊지_않고_error를_보낸다() throws IOException {
        handler.afterConnectionEstablished(raw);
        given(chatCommandService.sendChat(any(), any(), any(), any()))
                .willThrow(new IllegalStateException("redis down"));

        handler.handleTextMessage(raw, new TextMessage("{\"type\":\"chat\",\"text\":\"열공\"}"));

        assertThat(sentPayloads()).anyMatch(p ->
                p.contains("\"type\":\"error\"") && p.contains("\"code\":\"SERVER_ERROR\""));
        org.mockito.Mockito.verify(raw, org.mockito.Mockito.never()).close(any());
    }

    @Test
    @DisplayName("[성공] 연결 수에 잡히지 않은 연결이 닫혀도 연결 수가 줄지 않는다.")
    void 연결_수에_잡히지_않은_연결이_닫혀도_연결_수가_줄지_않는다() {
        // afterConnectionEstablished 전에 실패한 연결: 방 id도, 연결 수 표시도 없다
        final WebSocketSession neverCounted = mock(WebSocketSession.class);
        when(neverCounted.getAttributes()).thenReturn(new HashMap<>());

        handler.afterConnectionClosed(neverCounted, CloseStatus.SERVER_ERROR);

        assertThat(meterRegistry.get("studypals.room.chat.ws.connections").gauge().value()).isZero();
    }

    @Test
    @DisplayName("[실패] 채팅이 거절되면 보낸 사람에게만 error를 보낸다.")
    void 채팅이_거절되면_보낸_사람에게만_error를_보낸다() throws IOException {
        handler.afterConnectionEstablished(raw);
        given(chatCommandService.sendChat(any(), any(), any(), any())).willThrow(new RoomException(NOT_IN_ROOM));

        handler.handleTextMessage(raw, new TextMessage("{\"type\":\"chat\",\"text\":\"열공\"}"));

        assertThat(sentPayloads()).anyMatch(p ->
                p.contains("\"type\":\"error\"") && p.contains("\"code\":\"NOT_IN_ROOM\""));
    }

    @Test
    @DisplayName("[실패] 알 수 없거나 깨진 메시지에는 error를 보낸다.")
    void 알_수_없거나_깨진_메시지에는_error를_보낸다() throws IOException {
        handler.afterConnectionEstablished(raw);

        handler.handleTextMessage(raw, new TextMessage("이건 json이 아니에요"));
        handler.handleTextMessage(raw, new TextMessage("{\"type\":\"fly\"}"));

        assertThat(sentPayloads().stream().filter(p -> p.contains("\"code\":\"BAD_REQUEST\"")).count())
                .isEqualTo(2);
        // 클라이언트가 보낸 type 값이 지표 태그로 새지 않는다 (알려진 값이 아니면 unknown)
        assertThat(meterRegistry.get("studypals.room.chat.ws.messages")
                .tag("direction", "in").tag("type", "unknown").counter().count()).isEqualTo(2.0);
        assertThat(meterRegistry.find("studypals.room.chat.ws.messages").tag("type", "fly").counter()).isNull();
    }

    @Test
    @DisplayName("[성공] 연결이 닫히면 등록을 해제하고 종료 사유를 기록한다.")
    void 연결이_닫히면_등록을_해제하고_종료_사유를_기록한다() {
        handler.afterConnectionEstablished(raw);

        handler.afterConnectionClosed(raw, CloseStatus.SERVICE_RESTARTED);

        assertThat(registry.connectionCount()).isZero();
        assertThat(meterRegistry.get("studypals.room.chat.ws.connections").gauge().value()).isZero();
        assertThat(meterRegistry.get("studypals.room.chat.ws.closed").tag("reason", "server_restart")
                .counter().count()).isEqualTo(1.0);
    }
}
