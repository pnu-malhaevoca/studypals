package com.studypals.studypals.room.application;

import static org.assertj.core.api.Assertions.assertThat;

import com.studypals.studypals.modules.room.application.RoomChatMetrics;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class RoomChatMetricsTest {

    @Test
    @DisplayName("[성공] 전달 방식 · 결과 조합은 이벤트가 없어도 0으로 등록돼 있다 (첫 이벤트부터 rate에 잡히도록).")
    void 전달_방식과_결과_조합은_시작할_때_0으로_등록된다() {
        final SimpleMeterRegistry registry = new SimpleMeterRegistry();
        new RoomChatMetrics(registry);

        for (final String transport : new String[] {"http", "websocket"}) {
            for (final String result : new String[] {
                    "success", "invalid_text", "not_in_room", "rate_limited", "error"}) {
                final var sent = registry.find("studypals.room.chat.sent")
                        .tag("transport", transport).tag("result", result).counter();
                assertThat(sent).as("sent %s/%s", transport, result).isNotNull();
                assertThat(sent.count()).isZero();
            }
            assertThat(registry.find("studypals.room.chat.delivered").tag("transport", transport).counter())
                    .isNotNull();
            assertThat(registry.find("studypals.room.chat.message.size").tag("transport", transport).summary())
                    .isNotNull();
        }
    }

    @Test
    @DisplayName("[성공] 사전 등록한 지표를 그대로 이어서 센다 (중복으로 만들지 않는다).")
    void 사전_등록한_지표를_이어서_센다() {
        final SimpleMeterRegistry registry = new SimpleMeterRegistry();
        final RoomChatMetrics metrics = new RoomChatMetrics(registry);

        metrics.recordSent("websocket", "success");
        metrics.recordSent("websocket", "success");
        metrics.recordMessageSize("websocket", 12);
        metrics.recordDelivered("http", 3);

        assertThat(registry.get("studypals.room.chat.sent").tag("transport", "websocket").tag("result", "success")
                .counter().count()).isEqualTo(2.0);
        assertThat(registry.get("studypals.room.chat.message.size").tag("transport", "websocket")
                .summary().totalAmount()).isEqualTo(12.0);
        assertThat(registry.get("studypals.room.chat.delivered").tag("transport", "http")
                .counter().count()).isEqualTo(3.0);
        assertThat(registry.find("studypals.room.chat.sent").counters()).hasSize(10);   // 2 x 5
    }
}
