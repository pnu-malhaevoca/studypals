package com.studypals.studypals.global.logging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import jakarta.servlet.http.Cookie;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

/**
 * 접근 로그가 main application.yml의 구조화 로그 설정을 거쳐 LokiStack 필터가 쓰는 필드 이름의 JSON 한 줄로 나오는지 검증한다.
 * traceId · spanId는 운영에서 Micrometer Tracing이 MDC에 넣는 값을 대신 넣는다 (실제 연동은 RequestLoggingTracingTest).
 */
class RequestLoggingFilterTest {

    private static final String TRACE_ID = "0af7651916cd43dd8448eb211c80319c";
    private static final String SPAN_ID = "b7ad6b7169203331";

    private final RequestLoggingFilter filter = new RequestLoggingFilter();

    private JsonLogCapture logs;

    @BeforeEach
    void setUp() throws Exception {
        logs = JsonLogCapture.of(RequestLoggingFilter.class);
        MDC.put("traceId", TRACE_ID);
        MDC.put("spanId", SPAN_ID);
    }

    @AfterEach
    void tearDown() {
        MDC.clear();
        logs.close();
    }

    @Test
    @DisplayName("[성공] 요청 하나를 LokiStack 필터용 필드 이름의 JSON 한 줄로 남긴다.")
    void 요청_하나를_LokiStack_필터용_필드_이름의_JSON_한_줄로_남긴다() throws Exception {
        final MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/rooms/1/heartbeat");
        final MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(request, response, (req, res) -> response.setStatus(201));

        final JsonNode log = logs.singleLine();
        assertThat(log.get("timestamp").asText()).isNotBlank();
        assertThat(log.get("level").asText()).isEqualTo("INFO");
        assertThat(log.get("method").asText()).isEqualTo("POST");
        assertThat(log.get("path").asText()).isEqualTo("/api/rooms/1/heartbeat");
        assertThat(log.get("status").isInt()).isTrue();
        assertThat(log.get("status").asInt()).isEqualTo(201);
        assertThat(log.get("latency_ms").isIntegralNumber()).isTrue();
        assertThat(log.get("latency_ms").asLong()).isNotNegative();
        assertThat(log.get("trace_id").asText()).isEqualTo(TRACE_ID);
        assertThat(log.get("span_id").asText()).isEqualTo(SPAN_ID);
        assertThat(log.has("@timestamp")).isFalse();
        assertThat(log.has("@version")).isFalse();
        assertThat(log.has("level_value")).isFalse();
        assertThat(log.has("traceId")).isFalse();
    }

    @Test
    @DisplayName("[성공] 쿼리 문자열 · 헤더 · 쿠키 · 본문은 로그에 남기지 않는다.")
    void 쿼리_문자열_헤더_쿠키_본문은_로그에_남기지_않는다() throws Exception {
        final MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/rooms/1/chat");
        request.setQueryString("q=query-secret");
        request.addHeader("Authorization", "header-secret");
        request.setCookies(new Cookie("sid", "cookie-secret"));
        request.setContent("body-secret".getBytes(StandardCharsets.UTF_8));
        final MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(request, response, (req, res) -> response.setStatus(200));

        assertThat(logs.singleLine().get("path").asText()).isEqualTo("/api/rooms/1/chat");
        assertThat(logs.raw()).doesNotContain("query-secret", "header-secret", "cookie-secret", "body-secret");
    }

    @Test
    @DisplayName("[성공] 처리되지 않은 예외가 필터 밖으로 나가면 500으로 남기고 예외를 다시 던진다.")
    void 처리되지_않은_예외가_필터_밖으로_나가면_500으로_남기고_예외를_다시_던진다() throws Exception {
        final MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/rooms");
        final MockHttpServletResponse response = new MockHttpServletResponse();

        assertThatThrownBy(() -> filter.doFilter(request, response, (req, res) -> {
            throw new IllegalStateException("boom");
        })).isInstanceOf(IllegalStateException.class);

        assertThat(logs.singleLine().get("status").asInt()).isEqualTo(500);
    }

    @Test
    @DisplayName("[성공] 응답이 커밋된 뒤 예외가 나면 이미 보낸 상태 코드를 남긴다.")
    void 응답이_커밋된_뒤_예외가_나면_이미_보낸_상태_코드를_남긴다() throws Exception {
        final MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/rooms");
        final MockHttpServletResponse response = new MockHttpServletResponse();

        assertThatThrownBy(() -> filter.doFilter(request, response, (req, res) -> {
            response.setStatus(200);
            response.setCommitted(true);
            throw new IllegalStateException("boom");
        })).isInstanceOf(IllegalStateException.class);

        assertThat(logs.singleLine().get("status").asInt()).isEqualTo(200);
    }
}
