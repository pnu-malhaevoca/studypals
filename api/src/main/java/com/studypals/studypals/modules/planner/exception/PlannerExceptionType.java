package com.studypals.studypals.modules.planner.exception;

import com.studypals.studypals.global.base.BaseExceptionType;
import org.springframework.http.HttpStatus;

public enum PlannerExceptionType implements BaseExceptionType {

    NOT_FOUND_SUBJECT(HttpStatus.NOT_FOUND, "과목을 찾을 수 없어요"),
    EXCEED_MAX_SUBJECTS(HttpStatus.BAD_REQUEST, "과목은 20개까지 만들 수 있어요"),
    INVALID_SUBJECT_NAME(HttpStatus.BAD_REQUEST, "과목 이름은(는) 1~20자로 입력해 주세요"),
    INVALID_SUBJECT_COLOR(HttpStatus.BAD_REQUEST, "색상 값이 올바르지 않아요"),
    NOT_FOUND_TASK(HttpStatus.NOT_FOUND, "할 일을 찾을 수 없어요"),
    EXCEED_MAX_TASKS(HttpStatus.BAD_REQUEST, "할 일은 300개까지 만들 수 있어요"),
    INVALID_TASK_TITLE(HttpStatus.BAD_REQUEST, "할 일은(는) 1~50자로 입력해 주세요"),
    INVALID_GOAL_MIN(HttpStatus.BAD_REQUEST, "목표 시간이 올바르지 않아요"),
    INVALID_MEMO_LENGTH(HttpStatus.BAD_REQUEST, "한마디은(는) 0~200자로 입력해 주세요"),
    INVALID_TIMETABLE(HttpStatus.BAD_REQUEST, "시간표 형식이 올바르지 않아요"),
    INVALID_DDAY_TITLE(HttpStatus.BAD_REQUEST, "D-DAY 이름은(는) 0~20자로 입력해 주세요"),
    INVALID_DDAY_DATE(HttpStatus.BAD_REQUEST, "D-DAY 날짜가 올바르지 않아요"),
    ;

    private final HttpStatus httpStatus;
    private final String errorMessage;

    PlannerExceptionType(final HttpStatus httpStatus, final String errorMessage) {
        this.httpStatus = httpStatus;
        this.errorMessage = errorMessage;
    }

    @Override
    public HttpStatus httpStatus() {
        return httpStatus;
    }

    @Override
    public String errorMessage() {
        return errorMessage;
    }
}
