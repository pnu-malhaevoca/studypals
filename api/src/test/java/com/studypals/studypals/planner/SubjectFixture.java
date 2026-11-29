package com.studypals.studypals.planner;

import com.studypals.studypals.modules.planner.domain.Subject;

public class SubjectFixture {

    public static Subject createSubject(final Long memberId) {
        return Subject.builder()
                .memberId(memberId)
                .name("운영체제")
                .color("#ff6b6b")
                .build();
    }
}
