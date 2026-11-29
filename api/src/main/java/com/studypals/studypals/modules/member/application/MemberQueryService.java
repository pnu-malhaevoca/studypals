package com.studypals.studypals.modules.member.application;

import com.studypals.studypals.modules.member.application.dto.response.MeResponse;
import com.studypals.studypals.modules.member.application.dto.response.MemberResponse;
import com.studypals.studypals.modules.member.domain.Member;
import com.studypals.studypals.modules.study.application.StudyRecordService;
import com.studypals.studypals.modules.study.application.dto.response.StudyRecordResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class MemberQueryService {

    private final StudyRecordService studyRecordService;

    public MeResponse getMe(final Member member) {
        final StudyRecordResponse today = studyRecordService.getStudyToday(member.getId());
        return MeResponse.of(MemberResponse.from(member), today);
    }
}
