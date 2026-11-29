package com.studypals.studypals.modules.planner.application;

import static com.studypals.studypals.modules.planner.exception.PlannerExceptionType.INVALID_TIMETABLE;

import com.studypals.studypals.modules.member.application.convenience.MemberConvenience;
import com.studypals.studypals.modules.planner.application.convenience.DailyPlanConvenience;
import com.studypals.studypals.modules.planner.application.dto.request.TimetableUpdateRequest;
import com.studypals.studypals.modules.planner.application.dto.response.PlannerResponse;
import com.studypals.studypals.modules.planner.domain.DailyPlan;
import com.studypals.studypals.modules.planner.domain.Subject;
import com.studypals.studypals.modules.planner.domain.TimetableSlot;
import com.studypals.studypals.modules.planner.domain.dao.DailyPlanRepository;
import com.studypals.studypals.modules.planner.domain.dao.SubjectRepository;
import com.studypals.studypals.modules.planner.domain.dao.TimetableSlotRepository;
import com.studypals.studypals.modules.planner.exception.PlannerException;
import com.studypals.studypals.modules.study.application.StudyRecordService;
import java.time.LocalDate;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
@Transactional
public class TimetableCommandService {

    private static final int TOTAL_SLOTS = 144;

    private final DailyPlanRepository dailyPlanRepository;
    private final TimetableSlotRepository timetableSlotRepository;
    private final SubjectRepository subjectRepository;

    private final MemberConvenience memberConvenience;
    private final DailyPlanConvenience dailyPlanConvenience;

    private final PlannerQueryService plannerQueryService;

    public PlannerResponse putTimetable(final Long memberId, final TimetableUpdateRequest request) {
        validateTimetableNotNull(request.timetable());
        memberConvenience.getValidateExistMemberWithLock(memberId);

        final LocalDate today = LocalDate.now(StudyRecordService.KST);
        final DailyPlan dailyPlan = dailyPlanRepository.findByMemberIdAndPlanDate(memberId, today)
                .orElseGet(() -> dailyPlanRepository.save(
                        DailyPlan.builder()
                                .memberId(memberId)
                                .planDate(today)
                                .build()
                ));

        final Set<Long> validSubjectIds = subjectRepository.findAllByMemberIdOrderByIdAsc(memberId)
                .stream()
                .map(Subject::getId)
                .collect(Collectors.toSet());

        timetableSlotRepository.deleteAllByDailyPlanId(dailyPlan.getId());

        final Set<Integer> seenSlots = new HashSet<>();
        for (final Map.Entry<String, Long> entry : request.timetable().entrySet()) {
            final Integer slot = parseSlot(entry.getKey());
            final Long subjectId = entry.getValue();
            if (slot != null && subjectId != null && validSubjectIds.contains(subjectId) && seenSlots.add(slot)) {
                timetableSlotRepository.save(
                        TimetableSlot.builder()
                                .dailyPlan(dailyPlan)
                                .slot(slot)
                                .subjectId(subjectId)
                                .build()
                );
            }
        }

        dailyPlanConvenience.evictTodayPlannerSnapshot(memberId);
        return plannerQueryService.getPlannerView(memberId, today);
    }

    private void validateTimetableNotNull(final Map<String, Long> timetable) {
        if (timetable == null) {
            throw new PlannerException(INVALID_TIMETABLE);
        }
    }

    private Integer parseSlot(final String rawSlot) {
        if (rawSlot == null || !rawSlot.matches("\\d{1,3}")) {
            return null;
        }
        final int slot = Integer.parseInt(rawSlot);
        return (slot >= 0 && slot < TOTAL_SLOTS) ? slot : null;
    }
}
