package com.studypals.studypals.modules.planner.application.dto.request;

import java.util.List;

public record DailyPlanUpdateRequest(

        Integer goalMin,

        List<Long> taskIds,

        String memo
) {

}
