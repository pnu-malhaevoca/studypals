package com.studypals.studypals.modules.member.application.dto.response;

import com.studypals.studypals.modules.member.domain.CharacterType;
import com.studypals.studypals.modules.member.domain.Member;

public record MemberResponse(

        Long id,

        String username,

        String name,

        CharacterType character
) {

    public static MemberResponse from(final Member member) {
        return new MemberResponse(
                member.getId(),
                member.getUsername(),
                member.getName(),
                member.getCharacter()
        );
    }
}
