package com.studypals.studypals.modules.planner.application.dto.response;

import java.util.List;
import java.util.Map;

public record PlannerSnapshotCache(

        List<SubjectSnapshot> subjects,

        List<TaskSnapshot> tasks,

        List<Long> todayTaskIds,

        Map<String, Long> timetable
) {

    public record SubjectSnapshot(Long id, String name, String color) {

    }

    public record TaskSnapshot(Long id, Long subjectId, String title, boolean done) {

    }
}
