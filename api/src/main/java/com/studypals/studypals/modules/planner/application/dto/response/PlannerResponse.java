package com.studypals.studypals.modules.planner.application.dto.response;

import com.studypals.studypals.modules.planner.domain.DDay;
import com.studypals.studypals.modules.planner.domain.Subject;
import com.studypals.studypals.modules.planner.domain.Task;
import com.studypals.studypals.modules.study.application.dto.response.StudyRecordResponse;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;

public record PlannerResponse(

        List<SubjectItem> subjects,

        List<TaskItem> tasks,

        DdayItem dday,

        boolean editable,

        DayItem day,

        StudyRecordResponse study
) {

    public record SubjectItem(Long id, String color, String name) {

        public static SubjectItem from(final Subject subject) {
            return new SubjectItem(subject.getId(), subject.getColor(), subject.getName());
        }
    }

    public record TaskItem(Long id, Long subjectId, boolean done, String doneAt, String title) {

        public static TaskItem from(final Task task) {
            return new TaskItem(
                    task.getId(),
                    task.getSubject().getId(),
                    task.isDone(),
                    task.getDoneAt() != null ? task.getDoneAt().format(DateTimeFormatter.BASIC_ISO_DATE) : null,
                    task.getTitle()
            );
        }
    }

    public record DdayItem(String title, String date) {

        public static DdayItem from(final DDay dday) {
            if (dday == null) {
                return null;
            }
            return new DdayItem(dday.getTitle(), dday.getTargetDate().format(DateTimeFormatter.BASIC_ISO_DATE));
        }
    }

    public record DayItem(String date, int goalMin, List<Long> taskIds, String memo, Map<String, Long> timetable) {

    }
}
