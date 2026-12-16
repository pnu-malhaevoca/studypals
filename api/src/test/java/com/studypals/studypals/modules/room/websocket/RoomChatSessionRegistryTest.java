package com.studypals.studypals.modules.room.websocket;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.studypals.studypals.modules.room.application.RoomChatMetrics;
import com.studypals.studypals.modules.room.application.RoomPresenceService;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.io.IOException;
import java.util.HashMap;
import java.util.concurrent.Executor;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.mockito.InOrder;
import org.springframework.web.socket.WebSocketSession;

class RoomChatSessionRegistryTest {

    private SimpleMeterRegistry meterRegistry;
    private RoomPresenceService presenceService;
    private RoomChatSessionRegistry registry;

    @BeforeEach
    void setUp() {
        meterRegistry = new SimpleMeterRegistry();
        presenceService = mock(RoomPresenceService.class);
        // 테스트에서는 전송을 호출한 스레드에서 바로 실행해 결과를 곧바로 확인한다
        registry = newRegistry(Runnable::run);
    }

    private RoomChatSessionRegistry newRegistry(final Executor executor) {
        return new RoomChatSessionRegistry(
                new ObjectMapper(),
                new RoomWebSocketMetrics(meterRegistry),
                new RoomChatMetrics(meterRegistry),
                presenceService,
                executor);
    }

    private WebSocketSession rawSession(final String id) {
        final WebSocketSession raw = mock(WebSocketSession.class);
        when(raw.getId()).thenReturn(id);
        when(raw.getAttributes()).thenReturn(new HashMap<>());
        when(raw.isOpen()).thenReturn(true);
        return raw;
    }

    private static final String CHAT_EVENT =
            "{\"type\":\"chat\",\"message\":{\"id\":\"1-0\",\"text\":\"안녕\"}}";

    @Test
    @DisplayName("[성공] 이벤트는 그 방에 등록된 연결에만 전달된다.")
    void 이벤트는_그_방에_등록된_연결에만_전달된다() throws IOException {
        final WebSocketSession inRoom = rawSession("a");
        final WebSocketSession otherRoom = rawSession("b");
        registry.register(10L, inRoom);
        registry.register(20L, otherRoom);

        registry.broadcast(10L, CHAT_EVENT);

        verify(inRoom).sendMessage(new TextMessage(CHAT_EVENT));
        verify(otherRoom, never()).sendMessage(any());
        assertThat(meterRegistry.get("studypals.room.chat.delivered").tag("transport", "websocket").counter().count())
                .isEqualTo(1.0);
    }

    @Test
    @DisplayName("[성공] 전송에 실패한 연결은 닫고 다른 연결에는 계속 전달한다.")
    void 전송에_실패한_연결은_닫고_다른_연결에는_계속_전달한다() throws IOException {
        final WebSocketSession broken = rawSession("broken");
        final WebSocketSession healthy = rawSession("healthy");
        doThrow(new IOException("closed")).when(broken).sendMessage(any());
        registry.register(10L, broken);
        registry.register(10L, healthy);

        registry.broadcast(10L, CHAT_EVENT);

        verify(broken).close(CloseStatus.SESSION_NOT_RELIABLE);
        verify(healthy).sendMessage(new TextMessage(CHAT_EVENT));
    }

    @Test
    @DisplayName("[성공] 등록을 해제하면 더 이상 전달되지 않는다.")
    void 등록을_해제하면_더_이상_전달되지_않는다() throws IOException {
        final WebSocketSession raw = rawSession("a");
        registry.register(10L, raw);
        registry.unregister(10L, raw);

        registry.broadcast(10L, CHAT_EVENT);

        verify(raw, never()).sendMessage(any());
        assertThat(registry.connectionCount()).isZero();
    }

    @Test
    @DisplayName("[성공] 서버가 종료되기 시작하면 모든 연결을 닫아 재연결하게 한다.")
    void 서버가_종료되기_시작하면_모든_연결을_닫는다() throws IOException {
        final WebSocketSession a = rawSession("a");
        final WebSocketSession b = rawSession("b");
        registry.register(10L, a);
        registry.register(20L, b);

        registry.closeAllOnShutdown();

        verify(a).close(CloseStatus.SERVICE_RESTARTED);
        verify(b).close(CloseStatus.SERVICE_RESTARTED);
    }

    @Test
    @DisplayName("[성공] 방을 닫으면 그 방의 연결만 닫고 다른 방의 연결은 그대로 둔다.")
    void 방을_닫으면_그_방의_연결만_닫는다() throws IOException {
        final WebSocketSession a = rawSession("a");
        final WebSocketSession b = rawSession("b");
        final WebSocketSession otherRoom = rawSession("other");
        registry.register(10L, a);
        registry.register(10L, b);
        registry.register(20L, otherRoom);

        registry.closeRoom(10L, RoomWebSocketMetrics.ROOM_DELETED);

        verify(a).close(RoomWebSocketMetrics.ROOM_DELETED);
        verify(b).close(RoomWebSocketMetrics.ROOM_DELETED);
        verify(otherRoom, never()).close(any());
    }

    @Test
    @DisplayName("[성공] 연결이 없는 방을 닫아도 오류가 나지 않는다.")
    void 연결이_없는_방을_닫아도_오류가_나지_않는다() {
        registry.closeRoom(999L, RoomWebSocketMetrics.ROOM_DELETED);

        assertThat(registry.connectionCount()).isZero();
    }

    @Test
    @DisplayName("[성공] 방 닫힘 이벤트를 받으면 그 방의 연결을 방 삭제 코드로 닫고 이벤트는 전달하지 않는다.")
    void 방_닫힘_이벤트를_받으면_그_방의_연결을_닫는다() throws IOException {
        final WebSocketSession inRoom = rawSession("a");
        final WebSocketSession otherRoom = rawSession("b");
        registry.register(10L, inRoom);
        registry.register(20L, otherRoom);

        registry.dispatch(10L, "{\"type\":\"closed\"}");

        verify(inRoom).close(RoomWebSocketMetrics.ROOM_DELETED);
        verify(inRoom, never()).sendMessage(any());
        verify(otherRoom, never()).close(any());
    }

    @Test
    @DisplayName("[성공] 방 닫힘 이벤트를 받은 스레드는 연결을 직접 닫지 않고 별도 실행기에 맡긴다 (느린 연결이 구독을 막지 않게).")
    void 방_닫힘_이벤트는_구독_스레드에서_직접_닫지_않는다() throws IOException {
        final java.util.Queue<Runnable> queued = new java.util.ArrayDeque<>();
        final RoomChatSessionRegistry deferred = newRegistry(queued::add);
        final WebSocketSession a = rawSession("a");
        final WebSocketSession b = rawSession("b");
        deferred.register(10L, a);
        deferred.register(10L, b);

        deferred.dispatch(10L, "{\"type\":\"closed\"}");

        // 이벤트를 받은 시점에는 아무것도 닫히지 않았고, 연결마다 닫기 작업이 따로 쌓였다
        verify(a, never()).close(any());
        verify(b, never()).close(any());
        assertThat(queued).hasSize(2);
        queued.forEach(Runnable::run);
        verify(a).close(RoomWebSocketMetrics.ROOM_DELETED);
        verify(b).close(RoomWebSocketMetrics.ROOM_DELETED);
    }

    @Test
    @DisplayName("[성공] 채팅 이벤트는 닫지 않고 연결에 전달한다.")
    void 채팅_이벤트는_닫지_않고_전달한다() throws IOException {
        final WebSocketSession raw = rawSession("a");
        registry.register(10L, raw);

        registry.dispatch(10L, CHAT_EVENT);

        verify(raw).sendMessage(new TextMessage(CHAT_EVENT));
        verify(raw, never()).close(any());
    }

    @Test
    @DisplayName("[성공] 오래 아무 메시지가 없는 연결은 유휴로 닫는다.")
    void 오래_아무_메시지가_없는_연결은_유휴로_닫는다() throws IOException {
        final WebSocketSession stale = rawSession("stale");
        final WebSocketSession fresh = rawSession("fresh");
        registry.register(10L, stale);
        registry.register(10L, fresh);
        stale.getAttributes().put(RoomChatSessionRegistry.ATTR_LAST_SEEN, System.currentTimeMillis() - 120_000L);

        registry.sweepSessions();

        verify(stale).close(CloseStatus.POLICY_VIOLATION);
        verify(fresh, never()).close(any());
    }

    @Test
    @DisplayName("[성공] 한 연결에는 쌓인 순서대로 전달된다.")
    void 한_연결에는_쌓인_순서대로_전달된다() throws IOException {
        final WebSocketSession raw = rawSession("a");
        registry.register(10L, raw);
        final String first = "{\"type\":\"chat\",\"message\":{\"id\":\"1-0\"}}";
        final String second = "{\"type\":\"chat\",\"message\":{\"id\":\"2-0\"}}";

        registry.broadcast(10L, first);
        registry.broadcast(10L, second);

        final InOrder order = inOrder(raw);
        order.verify(raw).sendMessage(new TextMessage(first));
        order.verify(raw).sendMessage(new TextMessage(second));
    }

    @Test
    @DisplayName("[성공] 따라오지 못하고 쌓이기만 하는 연결은 닫고, 전달을 호출한 쪽은 막히지 않는다.")
    void 따라오지_못하는_연결은_닫는다() throws IOException {
        // 전송 스레드가 멈춰 있는 상황: 실행기가 아무것도 실행하지 않는다
        final RoomChatSessionRegistry stalled = newRegistry(task -> { });
        final WebSocketSession slow = rawSession("slow");
        stalled.register(10L, slow);

        for (int i = 0; i < 205; i++) {
            stalled.broadcast(10L, CHAT_EVENT);   // 여기서 블로킹되지 않고 바로 돌아와야 한다
        }

        verify(slow, never()).sendMessage(any());
        // 상한(200)을 넘기는 순간 한 번 닫는다 (세션 래퍼는 이미 닫는 중이면 이후 닫기를 무시한다)
        verify(slow, times(1)).close(CloseStatus.SESSION_NOT_RELIABLE);
    }

    @Test
    @DisplayName("[성공] 방에서 나간 사람의 연결은 점검 때 닫는다.")
    void 방에서_나간_사람의_연결은_점검_때_닫는다() throws IOException {
        final WebSocketSession left = rawSession("left");
        final WebSocketSession stays = rawSession("stays");
        registry.register(10L, left);
        registry.register(10L, stays);
        left.getAttributes().put(RoomChatSessionRegistry.ATTR_MEMBER_ID, 1L);
        stays.getAttributes().put(RoomChatSessionRegistry.ATTR_MEMBER_ID, 2L);
        org.mockito.BDDMockito.given(presenceService.isMemberActiveInRoom(10L, 1L)).willReturn(false);
        org.mockito.BDDMockito.given(presenceService.isMemberActiveInRoom(10L, 2L)).willReturn(true);

        registry.sweepSessions();

        verify(left).close(RoomWebSocketMetrics.LEFT_ROOM);
        verify(stays, never()).close(any());
    }

    @Test
    @DisplayName("[성공] 접속 여부를 확인하다 Redis 오류가 나도 연결을 끊지 않는다.")
    void 접속_여부_확인_중_오류가_나도_연결을_끊지_않는다() throws IOException {
        final WebSocketSession raw = rawSession("a");
        registry.register(10L, raw);
        raw.getAttributes().put(RoomChatSessionRegistry.ATTR_MEMBER_ID, 1L);
        org.mockito.BDDMockito.given(presenceService.isMemberActiveInRoom(10L, 1L))
                .willThrow(new IllegalStateException("redis down"));

        registry.sweepSessions();

        verify(raw, never()).close(any());
    }
}
