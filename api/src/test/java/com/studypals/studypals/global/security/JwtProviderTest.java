package com.studypals.studypals.global.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

class JwtProviderTest {

    private static final String SECRET_KEY = "c3R1ZHlwYWxzLWRldi1vbmx5LWp3dC1zZWNyZXQta2V5LTI1Ni1iaXRzLWxvbmc=";
    private static final long EXPIRE_MILLIS = 60_000L;

    private JwtProvider jwtProvider;

    @BeforeEach
    void setUp() {
        jwtProvider = new JwtProvider();
        ReflectionTestUtils.setField(jwtProvider, "secretKey", SECRET_KEY);
        ReflectionTestUtils.setField(jwtProvider, "expireTimeMilliSecond", EXPIRE_MILLIS);
        jwtProvider.init();
    }

    @Test
    @DisplayName("[성공] 직접 발급한 토큰은 유효하다고 판단한다.")
    void 직접_발급한_토큰은_유효하다고_판단한다() {
        final String token = jwtProvider.createToken(1L, List.of("ROLE_USER"), "tester");

        assertThat(jwtProvider.validateToken(token)).isTrue();
    }

    @Test
    @DisplayName("[성공] base64url이 아닌 문자가 섞인 토큰은 예외 없이 유효하지 않다고 판단한다.")
    void base64url이_아닌_문자가_섞인_토큰은_예외_없이_유효하지_않다고_판단한다() {
        final String brokenToken = "a!b.c.d";

        assertThatCode(() -> jwtProvider.validateToken(brokenToken)).doesNotThrowAnyException();
        assertThat(jwtProvider.validateToken(brokenToken)).isFalse();
    }

    @Test
    @DisplayName("[성공] 헤더가 JSON이 아닌 토큰은 예외 없이 유효하지 않다고 판단한다.")
    void 헤더가_JSON이_아닌_토큰은_예외_없이_유효하지_않다고_판단한다() {
        // "not-json"을 base64url로 인코딩한 헤더
        final String brokenToken = "bm90LWpzb24.e30.c2ln";

        assertThatCode(() -> jwtProvider.validateToken(brokenToken)).doesNotThrowAnyException();
        assertThat(jwtProvider.validateToken(brokenToken)).isFalse();
    }
}
