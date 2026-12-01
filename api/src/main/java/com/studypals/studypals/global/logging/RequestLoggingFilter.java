package com.studypals.studypals.global.logging;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.lang.NonNull;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * 요청 하나에 접근 로그 한 줄(method, path, status, latency_ms)을 남긴다.
 * <p>
 * 순서: Boot의 HTTP 관측 필터(HIGHEST_PRECEDENCE + 1)보다 안쪽이라 MDC에 traceId가 들어 있고,
 * Spring Security 필터 체인(-100)보다 바깥이라 401 · 403 응답도 기록한다.
 * Actuator는 관리 포트(8081)의 별도 컨텍스트라 이 필터가 걸리지 않아 프로브 요청은 남지 않는다.
 * <p>
 * 요청 본문 · 헤더 · 쿠키 · 쿼리 문자열은 남기지 않는다.
 */
@Slf4j
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 10)
public class RequestLoggingFilter extends OncePerRequestFilter {

    private static final int UNHANDLED_EXCEPTION_STATUS = HttpServletResponse.SC_INTERNAL_SERVER_ERROR;

    @Override
    protected void doFilterInternal(@NonNull final HttpServletRequest request,
                                    @NonNull final HttpServletResponse response,
                                    @NonNull final FilterChain filterChain) throws ServletException, IOException {
        final long startNanos = System.nanoTime();
        boolean completed = false;
        try {
            filterChain.doFilter(request, response);
            completed = true;
        } finally {
            final long latencyMs = (System.nanoTime() - startNanos) / 1_000_000L;
            log(request, resolveStatus(response, completed), latencyMs);
        }
    }

    // 예외가 필터 밖으로 나가면 아직 상태가 200일 수 있다. 응답이 커밋되기 전이면 컨테이너가 500으로 응답한다.
    private int resolveStatus(final HttpServletResponse response, final boolean completed) {
        if (!completed && !response.isCommitted()) {
            return UNHANDLED_EXCEPTION_STATUS;
        }
        return response.getStatus();
    }

    private void log(final HttpServletRequest request, final int status, final long latencyMs) {
        final String method = request.getMethod();
        final String path = request.getRequestURI();
        log.atInfo()
                .addKeyValue("method", method)
                .addKeyValue("path", path)
                .addKeyValue("status", status)
                .addKeyValue("latency_ms", latencyMs)
                .log("{} {} {} {}ms", method, path, status, latencyMs);
    }
}
