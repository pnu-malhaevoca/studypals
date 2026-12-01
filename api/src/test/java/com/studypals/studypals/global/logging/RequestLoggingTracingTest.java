package com.studypals.studypals.global.logging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.studypals.studypals.global.config.HealthController;
import com.studypals.studypals.global.security.JwtAuthenticationFilter;
import com.studypals.studypals.global.security.JwtProvider;
import com.studypals.studypals.global.security.SecurityConfig;
import com.studypals.studypals.global.security.handler.CustomAccessDeniedHandler;
import com.studypals.studypals.global.security.handler.CustomAuthenticationEntryPoint;
import com.studypals.studypals.modules.member.domain.dao.MemberRepository;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.actuate.autoconfigure.observation.web.servlet.WebMvcObservationAutoConfiguration;
import org.springframework.boot.actuate.autoconfigure.opentelemetry.OpenTelemetryAutoConfiguration;
import org.springframework.boot.actuate.autoconfigure.tracing.OpenTelemetryTracingAutoConfiguration;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.test.autoconfigure.actuate.observability.AutoConfigureObservability;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

/**
 * 운영과 같은 Micrometer Tracing(OTel bridge) 자동 설정을 켜고, HTTP 관측 필터가 MDC에 넣은 traceId가
 * 접근 로그의 trace_id로 나오는지 검증한다. 필터 순서(관측 필터 안쪽 · Security 바깥)가 바뀌면 깨진다.
 */
@WebMvcTest(controllers = HealthController.class)
@AutoConfigureObservability(metrics = false)
@ImportAutoConfiguration({
        OpenTelemetryAutoConfiguration.class,
        OpenTelemetryTracingAutoConfiguration.class,
        WebMvcObservationAutoConfiguration.class
})
@Import({
        SecurityConfig.class,
        JwtAuthenticationFilter.class,
        CustomAuthenticationEntryPoint.class,
        CustomAccessDeniedHandler.class
})
class RequestLoggingTracingTest {

    private static final String HEX_32 = "[0-9a-f]{32}";
    private static final String HEX_16 = "[0-9a-f]{16}";

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private JdbcTemplate jdbcTemplate;
    @MockitoBean
    private RedisConnectionFactory redisConnectionFactory;
    @MockitoBean
    private JwtProvider jwtProvider;
    @MockitoBean
    private MemberRepository memberRepository;

    @Test
    @DisplayName("[성공] 요청마다 새 traceId를 만들어 접근 로그의 trace_id · span_id로 남긴다.")
    void 요청마다_새_traceId를_만들어_접근_로그의_trace_id_span_id로_남긴다() throws Exception {
        try (JsonLogCapture logs = JsonLogCapture.of(RequestLoggingFilter.class)) {
            mockMvc.perform(get("/api/livez")).andExpect(status().isOk());
            mockMvc.perform(get("/api/livez")).andExpect(status().isOk());

            final List<JsonNode> lines = logs.lines();
            assertThat(lines).hasSize(2);
            final String firstTraceId = lines.get(0).path("trace_id").asText();
            final String secondTraceId = lines.get(1).path("trace_id").asText();
            assertThat(firstTraceId).matches(HEX_32);
            assertThat(secondTraceId).matches(HEX_32).isNotEqualTo(firstTraceId);
            assertThat(lines.get(0).path("span_id").asText()).matches(HEX_16);
        }
    }

    @Test
    @DisplayName("[성공] 들어온 W3C traceparent 헤더의 trace id를 이어받는다.")
    void 들어온_W3C_traceparent_헤더의_trace_id를_이어받는다() throws Exception {
        final String traceId = "0af7651916cd43dd8448eb211c80319c";

        try (JsonLogCapture logs = JsonLogCapture.of(RequestLoggingFilter.class)) {
            mockMvc.perform(get("/api/livez").header("traceparent", "00-" + traceId + "-b7ad6b7169203331-01"))
                    .andExpect(status().isOk());

            assertThat(logs.singleLine().path("trace_id").asText()).isEqualTo(traceId);
        }
    }

    @Test
    @DisplayName("[성공] Spring Security가 막은 401 응답도 trace_id와 함께 남긴다.")
    void Spring_Security가_막은_401_응답도_trace_id와_함께_남긴다() throws Exception {
        try (JsonLogCapture logs = JsonLogCapture.of(RequestLoggingFilter.class)) {
            mockMvc.perform(get("/api/rooms")).andExpect(status().isUnauthorized());

            final JsonNode log = logs.singleLine();
            assertThat(log.path("path").asText()).isEqualTo("/api/rooms");
            assertThat(log.path("status").asInt()).isEqualTo(401);
            assertThat(log.path("trace_id").asText()).matches(HEX_32);
        }
    }
}
