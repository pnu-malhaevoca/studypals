package com.studypals.studypals.modules.room.exception;

import com.studypals.studypals.global.base.BaseExceptionType;
import org.springframework.http.HttpStatus;

public enum RoomExceptionType implements BaseExceptionType {

    NOT_FOUND_ROOM(HttpStatus.NOT_FOUND, "방을 찾을 수 없어요"),
    FORBIDDEN_PRIVATE_ROOM(HttpStatus.FORBIDDEN, "비공개 방이에요. 방 코드로 입장해 주세요"),
    INVALID_ROOM_NAME(HttpStatus.BAD_REQUEST, "방 이름은(는) 1~20자로 입력해 주세요"),
    INVALID_MAX_MEMBERS(HttpStatus.BAD_REQUEST, "인원은 4, 6, 8명 중에서 골라 주세요"),
    JOIN_CODE_RATE_LIMITED(HttpStatus.TOO_MANY_REQUESTS, "코드 입력이 너무 많아요. 1분 뒤 다시 시도해 주세요"),
    NOT_FOUND_ROOM_BY_CODE(HttpStatus.NOT_FOUND, "해당 코드의 방이 없어요"),
    ROOM_FULL(HttpStatus.CONFLICT, "방이 가득 찼어요"),
    FORBIDDEN_NOT_OWNER(HttpStatus.FORBIDDEN, "방장만 할 수 있어요"),
    MAX_BELOW_CURRENT_MEMBERS(HttpStatus.CONFLICT, "현재 접속 인원보다 적게 줄일 수 없어요"),
    NOT_IN_ROOM(HttpStatus.FORBIDDEN, "방에 입장한 상태에서만 채팅을 보낼 수 있어요"),
    INVALID_CHAT_TEXT(HttpStatus.BAD_REQUEST, "채팅은 1~200자로 입력해 주세요"),
    CHAT_RATE_LIMITED(HttpStatus.TOO_MANY_REQUESTS, "채팅이 너무 빨라요. 잠시 후 다시 시도해 주세요"),
    ;

    private final HttpStatus httpStatus;
    private final String errorMessage;

    RoomExceptionType(final HttpStatus httpStatus, final String errorMessage) {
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
