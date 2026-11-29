package com.studypals.studypals.member;

import com.studypals.studypals.modules.member.domain.CharacterType;
import com.studypals.studypals.modules.member.domain.Member;

public class MemberFixture {

    public static Member createMember() {
        return Member.builder()
                .username("testuser")
                .name("테스트회원")
                .character(CharacterType.BEAR)
                .password("{noop}123456")
                .build();
    }

    public static Member createMemberWithUsername(final String username) {
        return Member.builder()
                .username(username)
                .name("테스트회원")
                .character(CharacterType.RABBIT)
                .password("{noop}123456")
                .build();
    }
}
