package com.studypals.studypals.modules.room.exception;

import com.studypals.studypals.global.base.BaseException;
import com.studypals.studypals.global.base.BaseExceptionType;

public class RoomException extends BaseException {

    private final RoomExceptionType exceptionType;

    public RoomException(final RoomExceptionType exceptionType) {
        super(exceptionType.errorMessage());
        this.exceptionType = exceptionType;
    }

    @Override
    public BaseExceptionType exceptionType() {
        return exceptionType;
    }
}
