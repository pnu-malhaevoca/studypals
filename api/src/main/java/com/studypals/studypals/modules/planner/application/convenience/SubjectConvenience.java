package com.studypals.studypals.modules.planner.application.convenience;

import static com.studypals.studypals.modules.planner.exception.PlannerExceptionType.NOT_FOUND_SUBJECT;

import com.studypals.studypals.modules.planner.domain.Subject;
import com.studypals.studypals.modules.planner.domain.dao.SubjectRepository;
import com.studypals.studypals.modules.planner.exception.PlannerException;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class SubjectConvenience {

    private final SubjectRepository subjectRepository;

    public Subject getValidateExistSubject(final Long subjectId, final Long memberId) {
        return subjectRepository.findByIdAndMemberId(subjectId, memberId)
                .orElseThrow(() -> new PlannerException(NOT_FOUND_SUBJECT));
    }
}
