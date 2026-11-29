package com.studypals.studypals.global.error;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;

class ExceptionAdviceTest {

    private final ExceptionAdvice exceptionAdvice = new ExceptionAdvice();

    @Test
    @DisplayName("[성공] 지원하지 않는 메서드로 요청하면 404와 없는 API 문구를 돌려준다.")
    void 지원하지_않는_메서드로_요청하면_404와_없는_API_문구를_돌려준다() {
        final ResponseEntity<ExceptionResponse> response = exceptionAdvice.notFoundApiException(
                new HttpRequestMethodNotSupportedException("DELETE"));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(response.getBody()).isEqualTo(new ExceptionResponse("없는 API예요"));
    }

    @Test
    @DisplayName("[성공] 상태 코드가 정해진 4xx 예외는 500이 아니라 그 상태 코드를 돌려준다.")
    void 상태_코드가_정해진_4xx_예외는_500이_아니라_그_상태_코드를_돌려준다() {
        final ResponseEntity<ExceptionResponse> response = exceptionAdvice.unexpectedException(
                new HttpMediaTypeNotSupportedException(MediaType.TEXT_PLAIN, List.of(MediaType.APPLICATION_JSON)));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.UNSUPPORTED_MEDIA_TYPE);
        assertThat(response.getBody()).isEqualTo(new ExceptionResponse("요청 값이 올바르지 않아요"));
    }

    @Test
    @DisplayName("[성공] 예상하지 못한 예외는 500과 서버 오류 문구를 돌려준다.")
    void 예상하지_못한_예외는_500과_서버_오류_문구를_돌려준다() {
        final ResponseEntity<ExceptionResponse> response = exceptionAdvice.unexpectedException(
                new IllegalStateException("boom"));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR);
        assertThat(response.getBody()).isEqualTo(new ExceptionResponse("서버 오류가 발생했어요"));
    }
}
