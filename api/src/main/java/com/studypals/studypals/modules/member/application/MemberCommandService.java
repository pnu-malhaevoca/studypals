package com.studypals.studypals.modules.member.application;

import static com.studypals.studypals.modules.member.exception.MemberExceptionType.ALREADY_EXIST_USERNAME;
import static com.studypals.studypals.modules.member.exception.MemberExceptionType.INVALID_CHARACTER;
import static com.studypals.studypals.modules.member.exception.MemberExceptionType.INVALID_CREDENTIALS;
import static com.studypals.studypals.modules.member.exception.MemberExceptionType.LOGIN_RATE_LIMITED;

import com.studypals.studypals.global.security.JwtProvider;
import com.studypals.studypals.global.util.RateLimitRedisUtil;
import com.studypals.studypals.modules.member.application.convenience.MemberConvenience;
import com.studypals.studypals.modules.member.application.dto.request.CharacterUpdateRequest;
import com.studypals.studypals.modules.member.application.dto.request.LoginRequest;
import com.studypals.studypals.modules.member.application.dto.request.SignUpRequest;
import com.studypals.studypals.modules.member.application.dto.response.AuthResponse;
import com.studypals.studypals.modules.member.application.dto.response.MemberResponse;
import com.studypals.studypals.modules.member.domain.CharacterType;
import com.studypals.studypals.modules.member.domain.Member;
import com.studypals.studypals.modules.member.domain.dao.MemberRepository;
import com.studypals.studypals.modules.member.exception.MemberException;
import java.util.List;
import java.util.Locale;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
@Transactional
public class MemberCommandService {

    private static final int LOGIN_RATE_LIMIT = 10;
    private static final long LOGIN_RATE_WINDOW_SECONDS = 60L;
    private static final String LOGIN_RATE_PREFIX = "rl:login:";
    private static final String DEFAULT_ROLE = "ROLE_USER";

    private final MemberRepository memberRepository;

    private final MemberConvenience memberConvenience;

    private final PasswordEncoder passwordEncoder;
    private final JwtProvider jwtProvider;
    private final RateLimitRedisUtil rateLimitRedisUtil;

    public SessionResult signUp(final SignUpRequest request) {
        final String username = request.username().trim().toLowerCase(Locale.ROOT);
        final String name = request.name().trim();
        memberConvenience.validateDuplicateUsername(username);

        final Member member = Member.builder()
                .username(username)
                .name(name)
                .character(CharacterType.random())
                .password(passwordEncoder.encode(request.password()))
                .build();

        final Member savedMember = saveMemberHandlingDuplicate(member);
        final String token = jwtProvider.createToken(savedMember.getId(), List.of(DEFAULT_ROLE), savedMember.getName());
        return new SessionResult(MemberResponse.from(savedMember), token);
    }

    public SessionResult login(final LoginRequest request) {
        final String username = request.username() == null
                ? ""
                : request.username().trim().toLowerCase(Locale.ROOT);
        final String password = request.password() == null ? "" : request.password();
        validateLoginRateLimit(username);

        final Member member = memberRepository.findByUsername(username)
                .filter(found -> passwordEncoder.matches(password, found.getPassword()))
                .orElseThrow(() -> new MemberException(INVALID_CREDENTIALS));

        final String token = jwtProvider.createToken(member.getId(), List.of(DEFAULT_ROLE), member.getName());
        return new SessionResult(MemberResponse.from(member), token);
    }

    public AuthResponse updateCharacter(final Member loginMember, final CharacterUpdateRequest request) {
        final CharacterType character = CharacterType.findByValue(request.character())
                .orElseThrow(() -> new MemberException(INVALID_CHARACTER));
        final Member member = memberConvenience.getValidateExistMember(loginMember.getId());
        member.updateCharacter(character);
        memberConvenience.evictProfileCache(member.getId());
        return AuthResponse.from(MemberResponse.from(member));
    }

    private void validateLoginRateLimit(final String username) {
        if (rateLimitRedisUtil.isRateLimited(
                LOGIN_RATE_PREFIX + username, LOGIN_RATE_LIMIT, LOGIN_RATE_WINDOW_SECONDS)) {
            throw new MemberException(LOGIN_RATE_LIMITED);
        }
    }

    private Member saveMemberHandlingDuplicate(final Member member) {
        try {
            return memberRepository.save(member);
        } catch (DataIntegrityViolationException e) {
            throw new MemberException(ALREADY_EXIST_USERNAME);
        }
    }

    public record SessionResult(MemberResponse user, String token) {

    }
}
