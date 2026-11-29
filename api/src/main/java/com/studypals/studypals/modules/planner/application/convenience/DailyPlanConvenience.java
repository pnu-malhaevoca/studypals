package com.studypals.studypals.modules.planner.application.convenience;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.studypals.studypals.global.util.CacheEvictEvent;
import com.studypals.studypals.global.util.CacheRedisUtil;
import com.studypals.studypals.modules.planner.application.dto.response.PlannerSnapshotCache;
import com.studypals.studypals.modules.planner.application.dto.response.PlannerSnapshotCache.SubjectSnapshot;
import com.studypals.studypals.modules.planner.application.dto.response.PlannerSnapshotCache.TaskSnapshot;
import com.studypals.studypals.modules.planner.domain.DailyPlan;
import com.studypals.studypals.modules.planner.domain.TimetableSlot;
import com.studypals.studypals.modules.planner.domain.dao.DailyPlanRepository;
import com.studypals.studypals.modules.planner.domain.dao.DailyPlanTaskRepository;
import com.studypals.studypals.modules.planner.domain.dao.SubjectRepository;
import com.studypals.studypals.modules.planner.domain.dao.TaskRepository;
import com.studypals.studypals.modules.planner.domain.dao.TimetableSlotRepository;
import com.studypals.studypals.modules.study.application.StudyRecordService;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class DailyPlanConvenience {

    private static final String PLANNER_CACHE_PREFIX = "cache:planner:";
    private static final long PLANNER_CACHE_TTL_HOURS = 1L;

    private final DailyPlanRepository dailyPlanRepository;
    private final DailyPlanTaskRepository dailyPlanTaskRepository;
    private final TimetableSlotRepository timetableSlotRepository;
    private final SubjectRepository subjectRepository;
    private final TaskRepository taskRepository;

    private final CacheRedisUtil cacheRedisUtil;
    private final ObjectMapper objectMapper;
    private final ApplicationEventPublisher eventPublisher;

    public PlannerSnapshotCache getTodayPlannerSnapshot(final Long memberId) {
        final LocalDate today = LocalDate.now(StudyRecordService.KST);
        final String key = snapshotKey(memberId, today);
        final Object cached = cacheRedisUtil.get(key);
        if (cached != null) {
            return objectMapper.convertValue(cached, PlannerSnapshotCache.class);
        }

        final List<SubjectSnapshot> subjects = subjectRepository.findAllByMemberIdOrderByIdAsc(memberId)
                .stream()
                .map(s -> new SubjectSnapshot(s.getId(), s.getName(), s.getColor()))
                .toList();
        final List<TaskSnapshot> tasks = taskRepository.findAllByMemberIdOrderByIdAsc(memberId)
                .stream()
                .map(t -> new TaskSnapshot(t.getId(), t.getSubject().getId(), t.getTitle(), t.isDone()))
                .toList();

        final Optional<DailyPlan> dailyPlanOpt = dailyPlanRepository.findByMemberIdAndPlanDate(memberId, today);
        final List<Long> todayTaskIds = dailyPlanOpt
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

        final PlannerSnapshotCache snapshot = new PlannerSnapshotCache(subjects, tasks, todayTaskIds, timetable);
        cacheRedisUtil.set(key, snapshot, PLANNER_CACHE_TTL_HOURS, TimeUnit.HOURS);
        return snapshot;
    }

    public void evictTodayPlannerSnapshot(final Long memberId) {
        final LocalDate today = LocalDate.now(StudyRecordService.KST);
        eventPublisher.publishEvent(new CacheEvictEvent(snapshotKey(memberId, today)));
    }

    private String snapshotKey(final Long memberId, final LocalDate date) {
        return PLANNER_CACHE_PREFIX + memberId + ":" + date.format(DateTimeFormatter.BASIC_ISO_DATE);
    }
}
