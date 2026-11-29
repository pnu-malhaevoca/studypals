package com.studypals.studypals.modules.planner.application;

import static com.studypals.studypals.modules.planner.exception.PlannerExceptionType.EXCEED_MAX_SUBJECTS;
import static com.studypals.studypals.modules.planner.exception.PlannerExceptionType.INVALID_SUBJECT_COLOR;
import static com.studypals.studypals.modules.planner.exception.PlannerExceptionType.INVALID_SUBJECT_NAME;

import com.studypals.studypals.modules.member.application.convenience.MemberConvenience;
import com.studypals.studypals.modules.planner.application.convenience.DailyPlanConvenience;
import com.studypals.studypals.modules.planner.application.convenience.SubjectConvenience;
import com.studypals.studypals.modules.planner.application.dto.request.SubjectCreateRequest;
import com.studypals.studypals.modules.planner.application.dto.request.SubjectUpdateRequest;
import com.studypals.studypals.modules.planner.application.dto.response.PlannerResponse;
import com.studypals.studypals.modules.planner.domain.Subject;
import com.studypals.studypals.modules.planner.domain.Task;
import com.studypals.studypals.modules.planner.domain.dao.DailyPlanRepository;
import com.studypals.studypals.modules.planner.domain.dao.DailyPlanTaskRepository;
import com.studypals.studypals.modules.planner.domain.dao.SubjectRepository;
import com.studypals.studypals.modules.planner.domain.dao.TaskRepository;
import com.studypals.studypals.modules.planner.exception.PlannerException;
import com.studypals.studypals.modules.study.application.StudyRecordService;
import java.time.LocalDate;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
@Transactional
public class SubjectCommandService {

    private static final int MAX_SUBJECTS = 20;
    private static final Pattern HEX_COLOR_PATTERN = Pattern.compile("^#[0-9a-fA-F]{6}$");

    private final SubjectRepository subjectRepository;
    private final TaskRepository taskRepository;
    private final DailyPlanRepository dailyPlanRepository;
    private final DailyPlanTaskRepository dailyPlanTaskRepository;

    private final MemberConvenience memberConvenience;
    private final SubjectConvenience subjectConvenience;
    private final DailyPlanConvenience dailyPlanConvenience;

    private final PlannerQueryService plannerQueryService;

    public PlannerResponse createSubject(final Long memberId, final SubjectCreateRequest request) {
        memberConvenience.getValidateExistMemberWithLock(memberId);
        validateSubjectLimit(memberId);

        final String name = validateName(request.name());
        final String color = validateColor(request.color());

        final Subject subject = Subject.builder()
                .memberId(memberId)
                .name(name)
                .color(color)
                .build();
        subjectRepository.save(subject);
        dailyPlanConvenience.evictTodayPlannerSnapshot(memberId);

        return plannerQueryService.getPlannerView(memberId, LocalDate.now(StudyRecordService.KST));
    }

    public PlannerResponse updateSubject(final Long memberId, final Long subjectId,
                                         final SubjectUpdateRequest request) {
        final Subject subject = subjectConvenience.getValidateExistSubject(subjectId, memberId);
        if (request.name() != null) {
            subject.updateName(validateName(request.name()));
        }
        if (request.color() != null) {
            subject.updateColor(validateColor(request.color()));
        }
        dailyPlanConvenience.evictTodayPlannerSnapshot(memberId);

        return plannerQueryService.getPlannerView(memberId, LocalDate.now(StudyRecordService.KST));
    }

    public PlannerResponse deleteSubject(final Long memberId, final Long subjectId) {
        final Subject subject = subjectConvenience.getValidateExistSubject(subjectId, memberId);
        final LocalDate today = LocalDate.now(StudyRecordService.KST);
        final List<Long> taskIds = taskRepository.findAllBySubjectId(subjectId)
                .stream()
                .map(Task::getId)
                .toList();
        if (!taskIds.isEmpty()) {
            dailyPlanRepository.findByMemberIdAndPlanDate(memberId, today)
                    .ifPresent(dp -> dailyPlanTaskRepository.deleteAllByDailyPlanIdAndTaskIdIn(dp.getId(), taskIds));
            taskRepository.softDeleteAllBySubjectId(subjectId);
        }
        subjectRepository.delete(subject);
        dailyPlanConvenience.evictTodayPlannerSnapshot(memberId);

        return plannerQueryService.getPlannerView(memberId, today);
    }

    private void validateSubjectLimit(final Long memberId) {
        if (subjectRepository.countByMemberId(memberId) >= MAX_SUBJECTS) {
            throw new PlannerException(EXCEED_MAX_SUBJECTS);
        }
    }

    private String validateName(final String rawName) {
        final String trimmed = rawName == null ? "" : rawName.trim();
        if (trimmed.isEmpty() || trimmed.length() > 20) {
            throw new PlannerException(INVALID_SUBJECT_NAME);
        }
        return trimmed;
    }

    private String validateColor(final String rawColor) {
        if (rawColor == null || !HEX_COLOR_PATTERN.matcher(rawColor).matches()) {
            throw new PlannerException(INVALID_SUBJECT_COLOR);
        }
        return rawColor.toLowerCase(Locale.ROOT);
    }
}
