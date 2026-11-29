package com.studypals.studypals.modules.member.application.dto.response;

public record AuthResponse(

        MemberResponse user
) {

    public static AuthResponse from(final MemberResponse user) {
        return new AuthResponse(user);
    }
}
