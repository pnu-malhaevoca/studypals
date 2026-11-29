package com.studypals.studypals.modules.member.application.dto.response;

import com.studypals.studypals.modules.study.application.dto.response.StudyRecordResponse;

public record MeResponse(

        MemberResponse user,

        StudyRecordResponse today
) {

    public static MeResponse of(final MemberResponse user, final StudyRecordResponse today) {
        return new MeResponse(user, today);
    }
}
