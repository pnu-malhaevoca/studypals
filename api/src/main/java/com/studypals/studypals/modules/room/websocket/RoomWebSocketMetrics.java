package com.studypals.studypals.modules.room.websocket;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;

/** 채팅 웹소켓 연결 · 메시지 · 네트워크 지표. 방 id · 회원 id는 값이 많아 태그로 쓰지 않는다. */
@Component
public class RoomWebSocketMetrics {

    public static final String REASON_DISABLED = "disabled";
    public static final String REASON_BAD_REQUEST = "bad_request";
    public static final String REASON_FORBIDDEN = "forbidden";
    public static final String REASON_NOT_FOUND = "not_found";
    public static final String REASON_NOT_IN_ROOM = "not_in_room";
    public static final String REASON_BAD_ORIGIN = "bad_origin";
    public static final String REASON_ERROR = "error";

    // 방에서 나간 사람의 연결을 서버가 닫을 때 쓰는 종료 코드 (4000번대는 애플리케이션이 정한다)
    public static final CloseStatus LEFT_ROOM = new CloseStatus(4403, "not_in_room");

    private final MeterRegistry registry;
    private final AtomicInteger connections = new AtomicInteger();

    public RoomWebSocketMetrics(final MeterRegistry registry) {
        this.registry = registry;
        Gauge.builder("studypals.room.chat.ws.connections", connections, AtomicInteger::get)
                .description("현재 열려 있는 채팅 웹소켓 연결 수")
                .register(registry);
    }

    public void opened() {
        connections.incrementAndGet();
        registry.counter("studypals.room.chat.ws.opened").increment();
    }

    /** 연결 종료. reason으로 정상 종료와 비정상 끊김, 서버 종료, 유휴 종료를 구분한다. */
    public void closed(final String reason, final Duration lifetime) {
        connections.decrementAndGet();
        registry.counter("studypals.room.chat.ws.closed", "reason", reason).increment();
        Timer.builder("studypals.room.chat.ws.session.duration")
                .register(registry)
                .record(lifetime);
    }

    public void handshakeRejected(final String reason) {
        registry.counter("studypals.room.chat.ws.handshake.rejected", "reason", reason).increment();
    }

    public void messageIn(final String type, final int bytes) {
        message("in", type, bytes);
    }

    public void messageOut(final String type, final int bytes) {
        message("out", type, bytes);
    }

    private void message(final String direction, final String type, final int bytes) {
        registry.counter("studypals.room.chat.ws.messages", "direction", direction, "type", type).increment();
        registry.counter("studypals.room.chat.ws.bytes", "direction", direction).increment(bytes);
    }

    public static String reasonOf(final CloseStatus status) {
        final int code = status.getCode();
        if (code == CloseStatus.NORMAL.getCode() || code == CloseStatus.GOING_AWAY.getCode()) {
            return "normal";
        }
        if (code == CloseStatus.SERVICE_RESTARTED.getCode()) {
            return "server_restart";
        }
        if (code == CloseStatus.NO_CLOSE_FRAME.getCode()) {
            return "abnormal";
        }
        if (code == CloseStatus.SESSION_NOT_RELIABLE.getCode()) {
            return "slow_consumer";
        }
        if (code == CloseStatus.POLICY_VIOLATION.getCode()) {
            return "idle_timeout";
        }
        if (code == LEFT_ROOM.getCode()) {
            return "left_room";
        }
        return "error";
    }
}
