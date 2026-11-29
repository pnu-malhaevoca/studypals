package com.studypals.studypals.modules.planner.application.dto.request;

import java.util.Map;

public record TimetableUpdateRequest(

        Map<String, Long> timetable
) {

}
