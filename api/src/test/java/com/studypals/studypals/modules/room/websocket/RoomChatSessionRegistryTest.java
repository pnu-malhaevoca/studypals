package com.studypals.studypals.modules.room.websocket;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.studypals.studypals.modules.room.application.RoomChatMetrics;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.io.IOException;
import java.util.HashMap;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;

class RoomChatSessionRegistryTest {

    private SimpleMeterRegistry meterRegistry;
    private RoomChatSessionRegistry registry;

    @BeforeEach
    void setUp() {
        meterRegistry = new SimpleMeterRegistry();
        registry = new RoomChatSessionRegistry(
                new ObjectMapper(), new RoomWebSocketMetrics(meterRegistry), new RoomChatMetrics(meterRegistry));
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
    @DisplayName("[성공] 오래 아무 메시지가 없는 연결은 유휴로 닫는다.")
    void 오래_아무_메시지가_없는_연결은_유휴로_닫는다() throws IOException {
        final WebSocketSession stale = rawSession("stale");
        final WebSocketSession fresh = rawSession("fresh");
        registry.register(10L, stale);
        registry.register(10L, fresh);
        stale.getAttributes().put(RoomChatSessionRegistry.ATTR_LAST_SEEN, System.currentTimeMillis() - 120_000L);

        registry.closeIdleSessions();

        verify(stale).close(CloseStatus.POLICY_VIOLATION);
        verify(fresh, never()).close(any());
    }
}
