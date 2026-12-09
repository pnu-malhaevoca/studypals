package com.studypals.studypals.room.api;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.studypals.studypals.global.security.JwtAuthenticationFilter;
import com.studypals.studypals.global.security.JwtProvider;
import com.studypals.studypals.global.security.SecurityConfig;
import com.studypals.studypals.global.security.handler.CustomAccessDeniedHandler;
import com.studypals.studypals.global.security.handler.CustomAuthenticationEntryPoint;
import com.studypals.studypals.modules.member.domain.dao.MemberRepository;
import com.studypals.studypals.modules.room.api.InternalChatTransportController;
import com.studypals.studypals.modules.room.application.RoomChatTransport;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest(controllers = InternalChatTransportController.class, properties = "app.internal-token=")
@Import({SecurityConfig.class, JwtAuthenticationFilter.class})
class InternalChatTransportDisabledTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private RoomChatTransport chatTransport;

    @MockitoBean
    private JwtProvider jwtProvider;

    @MockitoBean
    private CustomAccessDeniedHandler customAccessDeniedHandler;

    @MockitoBean
    private CustomAuthenticationEntryPoint customAuthenticationEntryPoint;

    @MockitoBean
    private MemberRepository memberRepository;

    @Test
    @DisplayName("[성공] 토큰을 설정하지 않은 환경에서는 내부 API가 없는 경로처럼 404다 (아무 토큰을 보내도).")
    void 토큰이_설정되지_않으면_404다() throws Exception {
        mockMvc.perform(get("/api/internal/chat-transport")).andExpect(status().isNotFound());
        mockMvc.perform(get("/api/internal/chat-transport").header("X-Internal-Token", ""))
                .andExpect(status().isNotFound());
    }
}
