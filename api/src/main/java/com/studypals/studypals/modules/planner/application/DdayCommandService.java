package com.studypals.studypals.modules.planner.application;

import static com.studypals.studypals.modules.planner.exception.PlannerExceptionType.INVALID_DDAY_DATE;
import static com.studypals.studypals.modules.planner.exception.PlannerExceptionType.INVALID_DDAY_TITLE;

import com.studypals.studypals.modules.planner.application.dto.request.DdayUpdateRequest;
import com.studypals.studypals.modules.planner.application.dto.response.PlannerResponse;
import com.studypals.studypals.modules.planner.domain.DDay;
import com.studypals.studypals.modules.planner.domain.dao.DDayRepository;
import com.studypals.studypals.modules.planner.exception.PlannerException;
import com.studypals.studypals.modules.study.application.StudyRecordService;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
@Transactional
public class DdayCommandService {

    private static final int MAX_TITLE_LENGTH = 20;

    private final DDayRepository ddayRepository;

    private final PlannerQueryService plannerQueryService;

    public PlannerResponse putDday(final Long memberId, final DdayUpdateRequest request) {
        final String title = validateAndTrimTitle(request.title());

        if (title.isEmpty()) {
            ddayRepository.deleteByMemberId(memberId);
        } else {
            final LocalDate targetDate = parseDate(request.date());
            final DDay dday = ddayRepository.findByMemberId(memberId)
                    .orElse(null);
            if (dday == null) {
                ddayRepository.save(
                        DDay.builder()
                                .memberId(memberId)
                                .title(title)
                                .targetDate(targetDate)
                                .build()
                );
            } else {
                dday.update(title, targetDate);
            }
        }

        return plannerQueryService.getPlannerView(memberId, LocalDate.now(StudyRecordService.KST));
    }

    private String validateAndTrimTitle(final String rawTitle) {
        final String title = rawTitle == null ? "" : rawTitle.trim();
        if (title.length() > MAX_TITLE_LENGTH) {
            throw new PlannerException(INVALID_DDAY_TITLE);
        }
        return title;
    }

    private LocalDate parseDate(final String rawDate) {
        if (rawDate == null || !rawDate.matches("\\d{8}")) {
            throw new PlannerException(INVALID_DDAY_DATE);
        }
        try {
            return LocalDate.parse(rawDate, DateTimeFormatter.BASIC_ISO_DATE);
        } catch (DateTimeParseException e) {
            throw new PlannerException(INVALID_DDAY_DATE);
        }
    }
}
