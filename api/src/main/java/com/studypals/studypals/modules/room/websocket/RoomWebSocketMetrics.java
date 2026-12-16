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

    // 방이 지워져 서버가 그 방의 모든 연결을 닫을 때 쓰는 종료 코드. 클라이언트는 이 코드를 받으면 다시 붙지 않아도 된다.
    public static final CloseStatus ROOM_DELETED = new CloseStatus(4404, "room_deleted");

    // 알려진 사유 · 종류. 시작할 때 0으로 등록해 둔다 (아래 생성자 설명 참고)
    private static final String[] CLOSE_REASONS = {
            "normal", "abnormal", "server_restart", "idle_timeout", "left_room", "room_deleted", "slow_consumer", "error"};
    private static final String[] REJECT_REASONS = {
            REASON_DISABLED, REASON_BAD_REQUEST, REASON_FORBIDDEN, REASON_NOT_FOUND,
            REASON_NOT_IN_ROOM, REASON_BAD_ORIGIN, REASON_ERROR};
    private static final String[] IN_TYPES = {"chat", "ping", "unknown"};
    private static final String[] OUT_TYPES = {"ready", "chats", "chat", "ack", "pong", "error"};

    private final MeterRegistry registry;
    private final AtomicInteger connections = new AtomicInteger();

    public RoomWebSocketMetrics(final MeterRegistry registry) {
        this.registry = registry;
        Gauge.builder("studypals.room.chat.ws.connections", connections, AtomicInteger::get)
                .description("현재 열려 있는 채팅 웹소켓 연결 수")
                .register(registry);
        // 처음 쓸 때 만들면 Prometheus의 rate()가 새 시리즈의 첫 증가를 놓친다(0에서 1로 바뀐 걸 못 본다).
        // 그러면 파드마다 첫 비정상 끊김이 대시보드에 안 잡히므로, 알려진 값은 0으로 미리 등록한다.
        registry.counter("studypals.room.chat.ws.opened");
        Timer.builder("studypals.room.chat.ws.session.duration").register(registry);
        for (final String reason : CLOSE_REASONS) {
            registry.counter("studypals.room.chat.ws.closed", "reason", reason);
        }
        for (final String reason : REJECT_REASONS) {
            registry.counter("studypals.room.chat.ws.handshake.rejected", "reason", reason);
        }
        for (final String type : IN_TYPES) {
            registry.counter("studypals.room.chat.ws.messages", "direction", "in", "type", type);
        }
        for (final String type : OUT_TYPES) {
            registry.counter("studypals.room.chat.ws.messages", "direction", "out", "type", type);
        }
        registry.counter("studypals.room.chat.ws.bytes", "direction", "in");
        registry.counter("studypals.room.chat.ws.bytes", "direction", "out");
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
        if (code == ROOM_DELETED.getCode()) {
            return "room_deleted";
        }
        return "error";
    }
}
