package com.studypals.studypals.modules.planner.application;

import static com.studypals.studypals.modules.planner.exception.PlannerExceptionType.EXCEED_MAX_TASKS;
import static com.studypals.studypals.modules.planner.exception.PlannerExceptionType.INVALID_TASK_TITLE;
import static com.studypals.studypals.modules.planner.exception.PlannerExceptionType.NOT_FOUND_SUBJECT;

import com.studypals.studypals.modules.member.application.convenience.MemberConvenience;
import com.studypals.studypals.modules.planner.application.convenience.DailyPlanConvenience;
import com.studypals.studypals.modules.planner.application.convenience.SubjectConvenience;
import com.studypals.studypals.modules.planner.application.convenience.TaskConvenience;
import com.studypals.studypals.modules.planner.application.dto.request.TaskCreateRequest;
import com.studypals.studypals.modules.planner.application.dto.request.TaskUpdateRequest;
import com.studypals.studypals.modules.planner.application.dto.response.PlannerResponse;
import com.studypals.studypals.modules.planner.domain.DailyPlan;
import com.studypals.studypals.modules.planner.domain.DailyPlanTask;
import com.studypals.studypals.modules.planner.domain.Subject;
import com.studypals.studypals.modules.planner.domain.Task;
import com.studypals.studypals.modules.planner.domain.dao.DailyPlanRepository;
import com.studypals.studypals.modules.planner.domain.dao.DailyPlanTaskRepository;
import com.studypals.studypals.modules.planner.domain.dao.TaskRepository;
import com.studypals.studypals.modules.planner.exception.PlannerException;
import com.studypals.studypals.modules.study.application.StudyRecordService;
import java.time.LocalDate;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
@Transactional
public class TaskCommandService {

    private static final int MAX_TASKS = 300;

    private final TaskRepository taskRepository;
    private final DailyPlanRepository dailyPlanRepository;
    private final DailyPlanTaskRepository dailyPlanTaskRepository;

    private final MemberConvenience memberConvenience;
    private final SubjectConvenience subjectConvenience;
    private final TaskConvenience taskConvenience;
    private final DailyPlanConvenience dailyPlanConvenience;

    private final PlannerQueryService plannerQueryService;

    public PlannerResponse createTask(final Long memberId, final TaskCreateRequest request) {
        memberConvenience.getValidateExistMemberWithLock(memberId);
        final Subject subject = getValidatedSubject(memberId, request.subjectId());
        validateTaskLimit(memberId);

        final String title = validateTitle(request.title());
        final Task task = taskRepository.save(
                Task.builder()
                        .memberId(memberId)
                        .subject(subject)
                        .title(title)
                        .build()
        );

        final LocalDate today = LocalDate.now(StudyRecordService.KST);
        if (Boolean.TRUE.equals(request.addToday())) {
            addTaskToTodayPlan(memberId, today, task);
        }
        dailyPlanConvenience.evictTodayPlannerSnapshot(memberId);

        return plannerQueryService.getPlannerView(memberId, today);
    }

    public PlannerResponse updateTask(final Long memberId, final Long taskId, final TaskUpdateRequest request) {
        final Task task = taskConvenience.getValidateExistTask(taskId, memberId);
        final LocalDate today = LocalDate.now(StudyRecordService.KST);
        if (request.title() != null) {
            task.updateTitle(validateTitle(request.title()));
        }
        if (request.done() != null) {
            task.updateDone(request.done(), today);
        }
        dailyPlanConvenience.evictTodayPlannerSnapshot(memberId);

        return plannerQueryService.getPlannerView(memberId, today);
    }

    public PlannerResponse deleteTask(final Long memberId, final Long taskId) {
        final Task task = taskConvenience.getValidateExistTask(taskId, memberId);
        final LocalDate today = LocalDate.now(StudyRecordService.KST);
        dailyPlanRepository.findByMemberIdAndPlanDate(memberId, today)
                .ifPresent(dp -> dailyPlanTaskRepository.deleteAllByDailyPlanIdAndTaskId(dp.getId(), taskId));
        taskRepository.delete(task);
        dailyPlanConvenience.evictTodayPlannerSnapshot(memberId);

        return plannerQueryService.getPlannerView(memberId, today);
    }

    private Subject getValidatedSubject(final Long memberId, final Long subjectId) {
        if (subjectId == null) {
            throw new PlannerException(NOT_FOUND_SUBJECT);
        }
        return subjectConvenience.getValidateExistSubject(subjectId, memberId);
    }

    private void validateTaskLimit(final Long memberId) {
        if (taskRepository.countByMemberId(memberId) >= MAX_TASKS) {
            throw new PlannerException(EXCEED_MAX_TASKS);
        }
    }

    private void addTaskToTodayPlan(final Long memberId, final LocalDate today, final Task task) {
        final DailyPlan dailyPlan = dailyPlanRepository.findByMemberIdAndPlanDate(memberId, today)
                .orElseGet(() -> dailyPlanRepository.save(
                        DailyPlan.builder()
                                .memberId(memberId)
                                .planDate(today)
                                .build()
                ));
        final int nextOrder = dailyPlanTaskRepository
                .findAllByDailyPlanIdOrderByItemOrderAsc(dailyPlan.getId())
                .size();
        dailyPlanTaskRepository.save(
                DailyPlanTask.builder()
                        .dailyPlan(dailyPlan)
                        .task(task)
                        .itemOrder(nextOrder)
                        .build()
        );
    }

    private String validateTitle(final String rawTitle) {
        final String trimmed = rawTitle == null ? "" : rawTitle.trim();
        if (trimmed.isEmpty() || trimmed.length() > 50) {
            throw new PlannerException(INVALID_TASK_TITLE);
        }
        return trimmed;
    }
}
