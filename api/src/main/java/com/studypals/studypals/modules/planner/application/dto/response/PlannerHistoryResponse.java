package com.studypals.studypals.modules.planner.application.dto.response;

import java.util.List;

public record PlannerHistoryResponse(

        List<HistoryDayItem> days
) {

    public record HistoryDayItem(

            String date,

            int goalMin,

            long totalSec,

            int planned,

            int done
    ) {

    }
}
