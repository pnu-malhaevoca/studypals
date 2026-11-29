package com.studypals.studypals.modules.study.application.dto.response;

import java.util.Map;

public record StudyRecordResponse(

        long totalSec,

        Map<String, Long> bySubject,

        Map<String, Long> bySlot
) {

    public static StudyRecordResponse empty() {
        return new StudyRecordResponse(0L, Map.of(), Map.of());
    }
}
