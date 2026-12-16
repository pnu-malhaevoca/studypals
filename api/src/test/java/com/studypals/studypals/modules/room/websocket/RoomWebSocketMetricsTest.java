package com.studypals.studypals.modules.room.websocket;

import static org.assertj.core.api.Assertions.assertThat;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.web.socket.CloseStatus;

class RoomWebSocketMetricsTest {

    private SimpleMeterRegistry meterRegistry;
    private RoomWebSocketMetrics metrics;

    @BeforeEach
    void setUp() {
        meterRegistry = new SimpleMeterRegistry();
        metrics = new RoomWebSocketMetrics(meterRegistry);
    }

    private double count(final String name, final String... tags) {
        final var counter = meterRegistry.find(name).tags(tags).counter();
        assertThat(counter).as("%s %s 가 시작할 때 등록돼 있어야 한다", name, String.join(",", tags)).isNotNull();
        return counter.count();
    }

    @Test
    @DisplayName("[성공] 알려진 사유 · 종류의 지표는 이벤트가 없어도 0으로 등록돼 있다 (첫 이벤트부터 rate에 잡히도록).")
    void 알려진_지표는_시작할_때_0으로_등록된다() {
        for (final String reason : new String[] {
                "normal", "abnormal", "server_restart", "idle_timeout", "left_room", "slow_consumer", "error"}) {
            assertThat(count("studypals.room.chat.ws.closed", "reason", reason)).isZero();
        }
        for (final String reason : new String[] {
                "disabled", "bad_request", "forbidden", "not_found", "not_in_room", "bad_origin", "error"}) {
            assertThat(count("studypals.room.chat.ws.handshake.rejected", "reason", reason)).isZero();
        }
        assertThat(count("studypals.room.chat.ws.messages", "direction", "in", "type", "chat")).isZero();
        assertThat(count("studypals.room.chat.ws.messages", "direction", "out", "type", "ack")).isZero();
        assertThat(count("studypals.room.chat.ws.bytes", "direction", "in")).isZero();
        assertThat(count("studypals.room.chat.ws.opened")).isZero();
    }

    @Test
    @DisplayName("[성공] 닫기 상태 코드는 모두 미리 등록된 사유로 바뀐다 (등록 안 된 사유가 생기지 않는다).")
    void 닫기_상태_코드는_등록된_사유로_바뀐다() {
        final CloseStatus[] statuses = {
                CloseStatus.NORMAL, CloseStatus.GOING_AWAY, CloseStatus.SERVICE_RESTARTED, CloseStatus.NO_CLOSE_FRAME,
                CloseStatus.SESSION_NOT_RELIABLE, CloseStatus.POLICY_VIOLATION, RoomWebSocketMetrics.LEFT_ROOM,
                RoomWebSocketMetrics.ROOM_DELETED, CloseStatus.SERVER_ERROR, CloseStatus.PROTOCOL_ERROR};
        for (final CloseStatus status : statuses) {
            final String reason = RoomWebSocketMetrics.reasonOf(status);
            metrics.opened();
            metrics.closed(reason, Duration.ofSeconds(1));
        }
        // 닫힌 건수는 모두 미리 등록된 사유 안에서만 늘었다
        final double registered = meterRegistry.find("studypals.room.chat.ws.closed").counters().stream()
                .mapToDouble(c -> c.count()).sum();
        assertThat(registered).isEqualTo(statuses.length);
        assertThat(meterRegistry.find("studypals.room.chat.ws.closed").counters()).hasSize(8);
    }
}
