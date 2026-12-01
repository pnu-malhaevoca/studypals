package com.studypals.studypals.global.version;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.studypals.studypals.global.security.JwtAuthenticationFilter;
import com.studypals.studypals.global.security.JwtProvider;
import com.studypals.studypals.global.security.SecurityConfig;
import com.studypals.studypals.global.security.handler.CustomAccessDeniedHandler;
import com.studypals.studypals.global.security.handler.CustomAuthenticationEntryPoint;
import com.studypals.studypals.modules.member.domain.dao.MemberRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest(
        controllers = VersionController.class,
        properties = {
                // test/resources/application.yml이 main 설정을 가리므로 main의 application.yml을 직접 읽어
                // APP_VERSION/GIT_SHA 환경변수 → app.version/app.git-sha 매핑까지 함께 검증한다.
                // 작업 디렉터리가 api/(Gradle)이든 저장소 루트(IDE)이든 찾도록 두 경로를 모두 둔다.
                "spring.config.location=optional:file:src/main/resources/application.yml,"
                        + "optional:file:api/src/main/resources/application.yml",
                "APP_VERSION=" + VersionControllerTest.TEST_APP_VERSION,
                "GIT_SHA=" + VersionControllerTest.TEST_GIT_SHA
        }
)
@Import({SecurityConfig.class, JwtAuthenticationFilter.class})
class VersionControllerTest {

    static final String TEST_APP_VERSION = "v1.2.3";
    static final String TEST_GIT_SHA = "a1b2c3d";

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private JwtProvider jwtProvider;

    @MockitoBean
    private CustomAccessDeniedHandler customAccessDeniedHandler;

    @MockitoBean
    private CustomAuthenticationEntryPoint customAuthenticationEntryPoint;

    @MockitoBean
    private MemberRepository memberRepository;

    @Test
    @DisplayName("[성공] 인증 없이 버전 API를 호출하면 환경변수로 주입한 이미지 태그와 커밋 SHA를 반환한다.")
    void 인증_없이_버전_API를_호출하면_환경변수로_주입한_이미지_태그와_커밋_SHA를_반환한다() throws Exception {
        mockMvc.perform(get("/api/version"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.appVersion").value(TEST_APP_VERSION))
                .andExpect(jsonPath("$.gitSha").value(TEST_GIT_SHA));
    }

    @Test
    @DisplayName("[성공] 버전 값이 빈 문자열로 주입되면 기본값 dev와 unknown을 반환한다.")
    void 버전_값이_빈_문자열로_주입되면_기본값_dev와_unknown을_반환한다() {
        final VersionController versionController = new VersionController("", "  ");

        assertThat(versionController.getVersion().getBody())
                .isEqualTo(VersionResponse.of(
                        VersionController.DEFAULT_APP_VERSION,
                        VersionController.DEFAULT_GIT_SHA
                ));
    }
}
