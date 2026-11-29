package com.studypals.studypals.modules.study.application;

import com.studypals.studypals.modules.study.application.dto.response.StudyRecordResponse;
import com.studypals.studypals.modules.study.domain.StudyDay;
import com.studypals.studypals.modules.study.domain.StudySlot;
import com.studypals.studypals.modules.study.domain.StudySubject;
import com.studypals.studypals.modules.study.domain.dao.StudyDayRepository;
import com.studypals.studypals.modules.study.domain.dao.StudySlotRepository;
import com.studypals.studypals.modules.study.domain.dao.StudySubjectRepository;
import java.time.LocalDate;
import java.util.Map;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class StudyRecordQueryService {

    private final StudyDayRepository studyDayRepository;
    private final StudySlotRepository studySlotRepository;
    private final StudySubjectRepository studySubjectRepository;

    private final StudyRecordService studyRecordService;

    public StudyRecordResponse getStudyOn(final Long memberId, final LocalDate date) {
        if (date.equals(LocalDate.now(StudyRecordService.KST))) {
            return studyRecordService.getStudyToday(memberId);
        }
        final long totalSec = studyDayRepository.findByMemberIdAndStudyDate(memberId, date)
                .map(day -> day.getTotalMs() / 1000L)
                .orElse(0L);
        final Map<String, Long> bySubject = studySubjectRepository.findAllByMemberIdAndStudyDate(memberId, date)
                .stream()
                .collect(Collectors.toMap(
                        s -> String.valueOf(s.getSubjectId()),
                        s -> s.getMs() / 1000L
                ));
        final Map<String, Long> bySlot = studySlotRepository.findAllByMemberIdAndStudyDate(memberId, date)
                .stream()
                .collect(Collectors.toMap(
                        s -> String.valueOf(s.getSlot()),
                        s -> s.getMs() / 1000L
                ));
        return new StudyRecordResponse(totalSec, bySubject, bySlot);
    }

    public Map<LocalDate, Long> getTotalSecBetween(final Long memberId, final LocalDate startDate,
                                                   final LocalDate endDate) {
        final Map<LocalDate, Long> result = studyDayRepository
                .findAllByMemberIdAndStudyDateBetween(memberId, startDate, endDate)
                .stream()
                .collect(Collectors.toMap(StudyDay::getStudyDate, day -> day.getTotalMs() / 1000L));
        final LocalDate today = LocalDate.now(StudyRecordService.KST);
        if (!today.isBefore(startDate) && !today.isAfter(endDate)) {
            result.put(today, studyRecordService.getTotalTodaySec(memberId));
        }
        return result;
    }
}
