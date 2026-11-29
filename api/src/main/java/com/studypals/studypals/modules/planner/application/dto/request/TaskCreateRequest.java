package com.studypals.studypals.modules.planner.application.dto.request;

public record TaskCreateRequest(

        Long subjectId,

        String title,

        Boolean addToday
) {

}
