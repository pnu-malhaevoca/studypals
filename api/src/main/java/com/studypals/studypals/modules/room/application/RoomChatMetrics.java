package com.studypals.studypals.modules.room.application;

import io.micrometer.core.instrument.DistributionSummary;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.stereotype.Component;

/**
 * 방 채팅 지표. 폴링과 웹소켓을 같은 이름으로 재서 비교할 수 있게 전달 방식을 transport 태그로 구분한다.
 * 방 id · 회원 id는 값 종류가 많아 지표가 폭증하므로 태그로 쓰지 않는다.
 */
@Component
public class RoomChatMetrics {

    // 전달 방식: HTTP 요청(채팅 전송 · 하트비트 응답에 실린 수신) / 웹소켓
    public static final String TRANSPORT_HTTP = "http";
    public static final String TRANSPORT_WEBSOCKET = "websocket";

    // 전송 결과
    public static final String RESULT_SUCCESS = "success";
    public static final String RESULT_INVALID_TEXT = "invalid_text";
    public static final String RESULT_NOT_IN_ROOM = "not_in_room";
    public static final String RESULT_RATE_LIMITED = "rate_limited";
    public static final String RESULT_ERROR = "error";

    private static final String[] TRANSPORTS = {TRANSPORT_HTTP, TRANSPORT_WEBSOCKET};
    private static final String[] RESULTS = {
            RESULT_SUCCESS, RESULT_INVALID_TEXT, RESULT_NOT_IN_ROOM, RESULT_RATE_LIMITED, RESULT_ERROR};

    private static final String SENT = "studypals.room.chat.sent";
    private static final String MESSAGE_SIZE = "studypals.room.chat.message.size";
    private static final String DELIVERED = "studypals.room.chat.delivered";

    private final MeterRegistry registry;

    public RoomChatMetrics(final MeterRegistry registry) {
        this.registry = registry;
        // 처음 쓸 때 만들면 Prometheus의 rate()가 새 시리즈의 첫 증가를 놓친다(0에서 1로 바뀐 걸 못 본다).
        // 알려진 값 조합은 시작할 때 0으로 만들어 두어 첫 이벤트부터 집계되고, 대시보드에도 0으로 보인다.
        for (final String transport : TRANSPORTS) {
            for (final String result : RESULTS) {
                registry.counter(SENT, "transport", transport, "result", result);
            }
            registry.counter(DELIVERED, "transport", transport);
            messageSize(transport);
        }
    }

    /** 채팅 전송 시도 수. result로 성공과 거절 사유를 나눈다. */
    public void recordSent(final String transport, final String result) {
        registry.counter(SENT, "transport", transport, "result", result).increment();
    }

    /** 전송에 성공한 메시지 본문 크기(UTF-8 바이트). */
    public void recordMessageSize(final String transport, final int bytes) {
        messageSize(transport).record(bytes);
    }

    private DistributionSummary messageSize(final String transport) {
        return DistributionSummary.builder(MESSAGE_SIZE)
                .baseUnit("bytes")
                .tag("transport", transport)
                .register(registry);
    }

    /** 수신자에게 실제로 내려간 채팅 수. 한 메시지가 방 인원만큼 여러 번 센다. */
    public void recordDelivered(final String transport, final int count) {
        if (count > 0) {
            registry.counter(DELIVERED, "transport", transport).increment(count);
        }
    }
}
