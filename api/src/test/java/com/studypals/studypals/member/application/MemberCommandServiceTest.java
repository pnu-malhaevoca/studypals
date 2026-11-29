package com.studypals.studypals.member.application;

import static com.studypals.studypals.modules.member.exception.MemberExceptionType.ALREADY_EXIST_USERNAME;
import static com.studypals.studypals.modules.member.exception.MemberExceptionType.INVALID_CHARACTER;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.verify;

import com.studypals.studypals.global.security.JwtProvider;
import com.studypals.studypals.global.util.RateLimitRedisUtil;
import com.studypals.studypals.member.MemberFixture;
import com.studypals.studypals.modules.member.application.MemberCommandService;
import com.studypals.studypals.modules.member.application.MemberCommandService.SessionResult;
import com.studypals.studypals.modules.member.application.convenience.MemberConvenience;
import com.studypals.studypals.modules.member.application.dto.request.CharacterUpdateRequest;
import com.studypals.studypals.modules.member.application.dto.request.SignUpRequest;
import com.studypals.studypals.modules.member.application.dto.response.AuthResponse;
import com.studypals.studypals.modules.member.domain.CharacterType;
import com.studypals.studypals.modules.member.domain.Member;
import com.studypals.studypals.modules.member.domain.dao.MemberRepository;
import com.studypals.studypals.modules.member.exception.MemberException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.crypto.password.PasswordEncoder;

@ExtendWith(MockitoExtension.class)
class MemberCommandServiceTest {

    @InjectMocks
    private MemberCommandService memberCommandService;

    @Mock
    private MemberRepository memberRepository;

    @Mock
    private MemberConvenience memberConvenience;

    @Mock
    private PasswordEncoder passwordEncoder;

    @Mock
    private JwtProvider jwtProvider;

    @Mock
    private RateLimitRedisUtil rateLimitRedisUtil;

    @Test
    @DisplayName("[성공] 회원가입 시 비밀번호를 인코딩하고 JWT 토큰을 발급한다.")
    void 회원가입_시_비밀번호를_인코딩하고_JWT_토큰을_발급한다() {
        final SignUpRequest request = new SignUpRequest("TestUser1", "password123", "테스터");
        final Member saved = MemberFixture.createMemberWithUsername("testuser1");
        given(passwordEncoder.encode("password123")).willReturn("{bcrypt}encoded");
        given(memberRepository.save(any(Member.class))).willReturn(saved);
        given(jwtProvider.createToken(any(), anyList(), anyString())).willReturn("jwt.token");

        final SessionResult result = memberCommandService.signUp(request);

        assertThat(result.user().username()).isEqualTo("testuser1");
        assertThat(result.token()).isEqualTo("jwt.token");
    }

    @Test
    @DisplayName("[실패] 이미 존재하는 아이디로는 회원가입할 수 없다.")
    void 이미_존재하는_아이디로는_회원가입할_수_없다() {
        final SignUpRequest request = new SignUpRequest("dupuser", "password123", "테스터");
        willThrow(new MemberException(ALREADY_EXIST_USERNAME))
                .given(memberConvenience).validateDuplicateUsername("dupuser");

        assertThatThrownBy(() -> memberCommandService.signUp(request))
                .isInstanceOf(MemberException.class)
                .hasMessage(ALREADY_EXIST_USERNAME.errorMessage());
    }

    @Test
    @DisplayName("[성공] 캐릭터 변경 시 변경 전에서 변경 후 값으로 바뀌고 캐시를 비운다.")
    void 캐릭터_변경_시_변경_전에서_변경_후_값으로_바뀌고_캐시를_비운다() {
        final Member member = MemberFixture.createMember();
        assertThat(member.getCharacter()).isEqualTo(CharacterType.BEAR);
        given(memberConvenience.getValidateExistMember(member.getId())).willReturn(member);

        final AuthResponse response = memberCommandService.updateCharacter(member, new CharacterUpdateRequest("dog"));

        assertThat(member.getCharacter()).isEqualTo(CharacterType.DOG);
        assertThat(response.user().character()).isEqualTo(CharacterType.DOG);
        verify(memberConvenience).evictProfileCache(member.getId());
    }

    @Test
    @DisplayName("[실패] 허용되지 않은 캐릭터 값이면 예외가 발생한다.")
    void 허용되지_않은_캐릭터_값이면_예외가_발생한다() {
        final Member member = MemberFixture.createMember();

        assertThatThrownBy(() -> memberCommandService.updateCharacter(member, new CharacterUpdateRequest("tiger")))
                .isInstanceOf(MemberException.class)
                .hasMessage(INVALID_CHARACTER.errorMessage());
    }
}
