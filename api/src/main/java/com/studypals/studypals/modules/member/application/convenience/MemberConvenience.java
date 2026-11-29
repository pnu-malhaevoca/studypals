package com.studypals.studypals.modules.member.application.convenience;

import static com.studypals.studypals.modules.member.exception.MemberExceptionType.ALREADY_EXIST_USERNAME;
import static com.studypals.studypals.modules.member.exception.MemberExceptionType.NOT_FOUND_MEMBER;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.studypals.studypals.global.util.CacheEvictEvent;
import com.studypals.studypals.global.util.CacheRedisUtil;
import com.studypals.studypals.modules.member.application.dto.response.MemberProfileCache;
import com.studypals.studypals.modules.member.domain.Member;
import com.studypals.studypals.modules.member.domain.dao.MemberRepository;
import com.studypals.studypals.modules.member.exception.MemberException;
import java.util.concurrent.TimeUnit;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class MemberConvenience {

    private static final String PROFILE_CACHE_PREFIX = "cache:member:";
    private static final long PROFILE_CACHE_TTL_HOURS = 1L;

    private final MemberRepository memberRepository;

    private final CacheRedisUtil cacheRedisUtil;
    private final ObjectMapper objectMapper;
    private final ApplicationEventPublisher eventPublisher;

    public Member getValidateExistMember(final Long memberId) {
        return memberRepository.findById(memberId)
                .orElseThrow(() -> new MemberException(NOT_FOUND_MEMBER));
    }

    public Member getValidateExistMemberWithLock(final Long memberId) {
        return memberRepository.findByIdWithLock(memberId)
                .orElseThrow(() -> new MemberException(NOT_FOUND_MEMBER));
    }

    public Member getValidateExistMemberByUsername(final String username) {
        return memberRepository.findByUsername(username)
                .orElseThrow(() -> new MemberException(NOT_FOUND_MEMBER));
    }

    public void validateDuplicateUsername(final String username) {
        if (memberRepository.existsByUsername(username)) {
            throw new MemberException(ALREADY_EXIST_USERNAME);
        }
    }

    public MemberProfileCache getCachedProfile(final Long memberId) {
        final String key = PROFILE_CACHE_PREFIX + memberId;
        final Object cached = cacheRedisUtil.get(key);
        if (cached != null) {
            return objectMapper.convertValue(cached, MemberProfileCache.class);
        }
        final Member member = getValidateExistMember(memberId);
        final MemberProfileCache profile = MemberProfileCache.from(member);
        cacheRedisUtil.set(key, profile, PROFILE_CACHE_TTL_HOURS, TimeUnit.HOURS);
        return profile;
    }

    public void evictProfileCache(final Long memberId) {
        eventPublisher.publishEvent(new CacheEvictEvent(PROFILE_CACHE_PREFIX + memberId));
    }
}
