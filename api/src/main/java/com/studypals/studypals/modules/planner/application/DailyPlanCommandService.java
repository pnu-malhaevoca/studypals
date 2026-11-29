package com.studypals.studypals.modules.planner.application;

import static com.studypals.studypals.modules.planner.exception.PlannerExceptionType.INVALID_MEMO_LENGTH;

import com.studypals.studypals.modules.member.application.convenience.MemberConvenience;
import com.studypals.studypals.modules.planner.application.convenience.DailyPlanConvenience;
import com.studypals.studypals.modules.planner.application.dto.request.DailyPlanUpdateRequest;
import com.studypals.studypals.modules.planner.application.dto.response.PlannerResponse;
import com.studypals.studypals.modules.planner.domain.DailyPlan;
import com.studypals.studypals.modules.planner.domain.DailyPlanTask;
import com.studypals.studypals.modules.planner.domain.Task;
import com.studypals.studypals.modules.planner.domain.dao.DailyPlanRepository;
import com.studypals.studypals.modules.planner.domain.dao.DailyPlanTaskRepository;
import com.studypals.studypals.modules.planner.domain.dao.TaskRepository;
import com.studypals.studypals.modules.planner.exception.PlannerException;
import com.studypals.studypals.modules.study.application.StudyRecordService;
import java.time.LocalDate;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
@Transactional
public class DailyPlanCommandService {

    private static final int MIN_GOAL_MIN = 0;
    private static final int MAX_GOAL_MIN = 1440;
    private static final int MAX_MEMO_LENGTH = 200;

    private final DailyPlanRepository dailyPlanRepository;
    private final DailyPlanTaskRepository dailyPlanTaskRepository;
    private final TaskRepository taskRepository;

    private final MemberConvenience memberConvenience;
    private final DailyPlanConvenience dailyPlanConvenience;

    private final PlannerQueryService plannerQueryService;

    public PlannerResponse putDailyPlan(final Long memberId, final DailyPlanUpdateRequest request) {
        memberConvenience.getValidateExistMemberWithLock(memberId);
        final LocalDate today = LocalDate.now(StudyRecordService.KST);
        final DailyPlan dailyPlan = dailyPlanRepository.findByMemberIdAndPlanDate(memberId, today)
                .orElseGet(() -> dailyPlanRepository.save(
                        DailyPlan.builder()
                                .memberId(memberId)
                                .planDate(today)
                                .build()
                ));

        if (request.goalMin() != null) {
            dailyPlan.updateGoalMin(Math.clamp(request.goalMin(), MIN_GOAL_MIN, MAX_GOAL_MIN));
        }

        if (request.memo() != null) {
            dailyPlan.updateMemo(validateMemo(request.memo()));
        }

        if (request.taskIds() != null) {
            replaceTodayTasks(memberId, dailyPlan, request.taskIds());
        }

        dailyPlanConvenience.evictTodayPlannerSnapshot(memberId);
        return plannerQueryService.getPlannerView(memberId, today);
    }

    private String validateMemo(final String rawMemo) {
        final String memo = rawMemo.trim();
        if (memo.length() > MAX_MEMO_LENGTH) {
            throw new PlannerException(INVALID_MEMO_LENGTH);
        }
        return memo;
    }

    private void replaceTodayTasks(final Long memberId, final DailyPlan dailyPlan, final List<Long> taskIds) {
        dailyPlanTaskRepository.deleteAllByDailyPlanId(dailyPlan.getId());
        dailyPlanTaskRepository.flush();

        final Map<Long, Task> taskMap = taskRepository.findAllByMemberIdOrderByIdAsc(memberId)
                .stream()
                .collect(Collectors.toMap(Task::getId, Function.identity()));

        final List<Long> uniqueValidIds = new LinkedHashSet<>(taskIds)
                .stream()
                .filter(taskMap::containsKey)
                .toList();

        for (int i = 0; i < uniqueValidIds.size(); i++) {
            final Task task = taskMap.get(uniqueValidIds.get(i));
            dailyPlanTaskRepository.save(
                    DailyPlanTask.builder()
                            .dailyPlan(dailyPlan)
                            .task(task)
                            .itemOrder(i)
                            .build()
            );
        }
    }
}
