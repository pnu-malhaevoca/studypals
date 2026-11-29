package com.studypals.studypals.global.security.annotation;

import static com.studypals.studypals.modules.member.exception.MemberExceptionType.NOT_FOUND_MEMBER;

import com.studypals.studypals.global.security.MemberDetails;
import com.studypals.studypals.modules.member.domain.Member;
import com.studypals.studypals.modules.member.domain.dao.MemberRepository;
import com.studypals.studypals.modules.member.exception.MemberException;
import lombok.RequiredArgsConstructor;
import org.springframework.core.MethodParameter;
import org.springframework.lang.NonNull;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.bind.support.WebDataBinderFactory;
import org.springframework.web.context.request.NativeWebRequest;
import org.springframework.web.method.support.HandlerMethodArgumentResolver;
import org.springframework.web.method.support.ModelAndViewContainer;

@Component
@RequiredArgsConstructor
public class MemberArgumentResolver implements HandlerMethodArgumentResolver {

    private final MemberRepository memberRepository;

    @Override
    public boolean supportsParameter(@NonNull final MethodParameter parameter) {
        return parameter.hasParameterAnnotation(LoginMember.class)
                && Member.class.isAssignableFrom(parameter.getParameterType());
    }

    @Override
    public Object resolveArgument(@NonNull final MethodParameter parameter,
                                  @NonNull final ModelAndViewContainer mavContainer,
                                  @NonNull final NativeWebRequest webRequest,
                                  @NonNull final WebDataBinderFactory binderFactory) {
        final Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication != null && authentication.getPrincipal() instanceof MemberDetails principal) {
            final Long memberId = principal.memberId();
            return memberRepository.findById(memberId)
                    .orElseThrow(() -> new MemberException(NOT_FOUND_MEMBER));
        }
        return null;
    }
}
