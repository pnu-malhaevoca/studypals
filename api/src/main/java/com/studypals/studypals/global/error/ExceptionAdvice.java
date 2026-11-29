package com.studypals.studypals.global.error;

import com.studypals.studypals.global.base.BaseException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.validation.FieldError;
import org.springframework.web.ErrorResponse;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

@Slf4j
@RestControllerAdvice
public class ExceptionAdvice {

    private static final String NOT_FOUND_API_MESSAGE = "없는 API예요";
    private static final String INVALID_REQUEST_MESSAGE = "요청 값이 올바르지 않아요";
    private static final String INVALID_JSON_MESSAGE = "JSON 형식이 아니에요";
    private static final String SERVER_ERROR_MESSAGE = "서버 오류가 발생했어요";

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ExceptionResponse> methodArgumentNotValidException(
            final MethodArgumentNotValidException e) {
        final String errorMessage = e.getBindingResult().getFieldErrors().stream()
                .map(FieldError::getDefaultMessage)
                .findFirst()
                .orElse(INVALID_REQUEST_MESSAGE);
        return ResponseEntity.badRequest().body(new ExceptionResponse(errorMessage));
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<ExceptionResponse> httpMessageNotReadableException(
            final HttpMessageNotReadableException e) {
        return ResponseEntity.badRequest().body(new ExceptionResponse(INVALID_JSON_MESSAGE));
    }

    @ExceptionHandler(BaseException.class)
    public ResponseEntity<ExceptionResponse> baseException(final BaseException e) {
        return ResponseEntity.status(e.exceptionType().httpStatus())
                .body(new ExceptionResponse(e.getMessage()));
    }

    // 중간 과제 api는 경로나 메서드가 맞지 않으면 모두 404 "없는 API예요"를 돌려줬다.
    @ExceptionHandler({NoResourceFoundException.class, HttpRequestMethodNotSupportedException.class})
    public ResponseEntity<ExceptionResponse> notFoundApiException(final Exception e) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND).body(new ExceptionResponse(NOT_FOUND_API_MESSAGE));
    }

    // 경로의 ID가 숫자가 아니면 그런 자원은 없으므로 404, 쿼리 값의 형식이 틀리면 400이다.
    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<ExceptionResponse> methodArgumentTypeMismatchException(
            final MethodArgumentTypeMismatchException e) {
        if (e.getParameter().hasParameterAnnotation(PathVariable.class)) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(new ExceptionResponse(NOT_FOUND_API_MESSAGE));
        }
        return ResponseEntity.badRequest().body(new ExceptionResponse(INVALID_REQUEST_MESSAGE));
    }

    // Spring MVC가 상태 코드를 정해 둔 예외(415, 필수 파라미터 누락 400 등)는 그 코드를 그대로 쓴다.
    // 클라이언트 잘못(4xx)은 5xx 지표와 에러 로그에 섞이지 않게 한다.
    @ExceptionHandler(Exception.class)
    public ResponseEntity<ExceptionResponse> unexpectedException(final Exception e) {
        final HttpStatusCode status = (e instanceof final ErrorResponse errorResponse)
                ? errorResponse.getStatusCode()
                : HttpStatus.INTERNAL_SERVER_ERROR;
        if (status.is4xxClientError()) {
            return ResponseEntity.status(status).body(new ExceptionResponse(INVALID_REQUEST_MESSAGE));
        }
        log.error("처리되지 않은 예외 발생", e);
        return ResponseEntity.status(status).body(new ExceptionResponse(SERVER_ERROR_MESSAGE));
    }
}
