package com.studypals.studypals.modules.planner.application;

import com.studypals.studypals.modules.planner.application.dto.response.PlannerHistoryResponse;
import com.studypals.studypals.modules.planner.application.dto.response.PlannerHistoryResponse.HistoryDayItem;
import com.studypals.studypals.modules.planner.application.dto.response.PlannerResponse;
import com.studypals.studypals.modules.planner.application.dto.response.PlannerResponse.DayItem;
import com.studypals.studypals.modules.planner.application.dto.response.PlannerResponse.DdayItem;
import com.studypals.studypals.modules.planner.application.dto.response.PlannerResponse.SubjectItem;
import com.studypals.studypals.modules.planner.application.dto.response.PlannerResponse.TaskItem;
import com.studypals.studypals.modules.planner.domain.DDay;
import com.studypals.studypals.modules.planner.domain.DailyPlan;
import com.studypals.studypals.modules.planner.domain.DailyPlanTask;
import com.studypals.studypals.modules.planner.domain.Task;
import com.studypals.studypals.modules.planner.domain.TimetableSlot;
import com.studypals.studypals.modules.planner.domain.dao.DDayRepository;
import com.studypals.studypals.modules.planner.domain.dao.DailyPlanRepository;
import com.studypals.studypals.modules.planner.domain.dao.DailyPlanTaskRepository;
import com.studypals.studypals.modules.planner.domain.dao.SubjectRepository;
import com.studypals.studypals.modules.planner.domain.dao.TaskRepository;
import com.studypals.studypals.modules.planner.domain.dao.TimetableSlotRepository;
import com.studypals.studypals.modules.study.application.StudyRecordQueryService;
import com.studypals.studypals.modules.study.application.StudyRecordService;
import com.studypals.studypals.modules.study.application.dto.response.StudyRecordResponse;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class PlannerQueryService {

    private static final int DEFAULT_GOAL_MIN = 120;
    private static final int HISTORY_DAYS = 7;

    private final SubjectRepository subjectRepository;
    private final TaskRepository taskRepository;
    private final DailyPlanRepository dailyPlanRepository;
    private final DailyPlanTaskRepository dailyPlanTaskRepository;
    private final TimetableSlotRepository timetableSlotRepository;
    private final DDayRepository ddayRepository;

    private final StudyRecordQueryService studyRecordQueryService;

    public PlannerResponse getPlanner(final Long memberId, final String rawDate) {
        final LocalDate targetDate = resolvePastOrToday(rawDate);
        return getPlannerView(memberId, targetDate);
    }

    public PlannerResponse getPlannerView(final Long memberId, final LocalDate date) {
        final LocalDate today = LocalDate.now(StudyRecordService.KST);
        final List<SubjectItem> subjects = subjectRepository.findAllByMemberIdOrderByIdAsc(memberId)
                .stream()
                .map(SubjectItem::from)
                .toList();
        final List<TaskItem> tasks = taskRepository.findAllByMemberIdOrderByIdAsc(memberId)
                .stream()
                .map(TaskItem::from)
                .toList();
        final DDay dday = ddayRepository.findByMemberId(memberId).orElse(null);

        final Optional<DailyPlan> dailyPlanOpt = dailyPlanRepository.findByMemberIdAndPlanDate(memberId, date);
        final int goalMin = dailyPlanOpt.map(DailyPlan::getGoalMin).orElse(DEFAULT_GOAL_MIN);
        final String memo = dailyPlanOpt.map(DailyPlan::getMemo).orElse("");
        final List<Long> taskIds = dailyPlanOpt
                .map(dp -> dailyPlanTaskRepository.findAllByDailyPlanIdOrderByItemOrderAsc(dp.getId())
                        .stream()
                        .map(dpt -> dpt.getTask().getId())
                        .toList())
                .orElse(List.of());
        final Map<String, Long> timetable = dailyPlanOpt
                .map(dp -> timetableSlotRepository.findAllByDailyPlanIdOrderBySlotAsc(dp.getId())
                        .stream()
                        .collect(Collectors.toMap(
                                ts -> String.valueOf(ts.getSlot()),
                                TimetableSlot::getSubjectId
                        )))
                .orElse(Map.of());

        final StudyRecordResponse study = studyRecordQueryService.getStudyOn(memberId, date);
        final DayItem dayItem = new DayItem(
                date.format(DateTimeFormatter.BASIC_ISO_DATE),
                goalMin,
                taskIds,
                memo,
                timetable
        );

        return new PlannerResponse(
                subjects,
                tasks,
                DdayItem.from(dday),
                date.equals(today),
                dayItem,
                study
        );
    }

    public PlannerHistoryResponse getHistory(final Long memberId) {
        final LocalDate today = LocalDate.now(StudyRecordService.KST);
        final LocalDate startDate = today.minusDays(HISTORY_DAYS - 1L);

        final Map<LocalDate, DailyPlan> planByDate = dailyPlanRepository
                .findAllByMemberIdAndPlanDateBetween(memberId, startDate, today)
                .stream()
                .collect(Collectors.toMap(DailyPlan::getPlanDate, Function.identity()));

        final List<Long> planIds = planByDate.values().stream().map(DailyPlan::getId).toList();
        final Map<Long, Integer> plannedCountByPlanId = planIds.isEmpty()
                ? Map.of()
                : dailyPlanTaskRepository.findAllByDailyPlanIdIn(planIds)
                        .stream()
                        .collect(Collectors.groupingBy(
                                dpt -> dpt.getDailyPlan().getId(),
                                Collectors.collectingAndThen(Collectors.counting(), Long::intValue)
                        ));

        final Map<LocalDate, Integer> doneCountByDate = taskRepository
                .findAllByMemberIdAndDoneAtBetween(memberId, startDate, today)
                .stream()
                .collect(Collectors.groupingBy(
                        Task::getDoneAt,
                        Collectors.collectingAndThen(Collectors.counting(), Long::intValue)
                ));

        final Map<LocalDate, Long> totalSecByDate = studyRecordQueryService.getTotalSecBetween(
                memberId, startDate, today);

        final List<HistoryDayItem> days = new ArrayList<>(HISTORY_DAYS);
        for (int n = HISTORY_DAYS - 1; n >= 0; n--) {
            final LocalDate date = today.minusDays(n);
            final DailyPlan plan = planByDate.get(date);
            final int goalMin = plan != null ? plan.getGoalMin() : DEFAULT_GOAL_MIN;
            final int planned = plan != null ? plannedCountByPlanId.getOrDefault(plan.getId(), 0) : 0;
            final int done = doneCountByDate.getOrDefault(date, 0);
            final long totalSec = totalSecByDate.getOrDefault(date, 0L);

            days.add(new HistoryDayItem(
                    date.format(DateTimeFormatter.BASIC_ISO_DATE),
                    goalMin,
                    totalSec,
                    planned,
                    done
            ));
        }
        return new PlannerHistoryResponse(days);
    }

    private LocalDate resolvePastOrToday(final String rawDate) {
        final LocalDate today = LocalDate.now(StudyRecordService.KST);
        if (rawDate == null || !rawDate.matches("\\d{8}")) {
            return today;
        }
        try {
            final LocalDate parsed = LocalDate.parse(rawDate, DateTimeFormatter.BASIC_ISO_DATE);
            return parsed.isAfter(today) ? today : parsed;
        } catch (DateTimeParseException e) {
            return today;
        }
    }
}
