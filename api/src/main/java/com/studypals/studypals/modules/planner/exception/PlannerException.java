package com.studypals.studypals.modules.planner.exception;

import com.studypals.studypals.global.base.BaseException;
import com.studypals.studypals.global.base.BaseExceptionType;

public class PlannerException extends BaseException {

    private final PlannerExceptionType exceptionType;

    public PlannerException(final PlannerExceptionType exceptionType) {
        super(exceptionType.errorMessage());
        this.exceptionType = exceptionType;
    }

    @Override
    public BaseExceptionType exceptionType() {
        return exceptionType;
    }
}
