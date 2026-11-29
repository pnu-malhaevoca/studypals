package com.studypals.studypals.modules.member.application.dto.response;

import com.studypals.studypals.modules.member.domain.Member;

public record MemberProfileCache(

        Long id,

        String name,

        String character
) {

    public static MemberProfileCache from(final Member member) {
        return new MemberProfileCache(
                member.getId(),
                member.getName(),
                member.getCharacter().getValue()
        );
    }
}
