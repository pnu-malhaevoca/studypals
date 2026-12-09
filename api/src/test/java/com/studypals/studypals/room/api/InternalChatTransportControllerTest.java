package com.studypals.studypals.room.api;

import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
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
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest(
        controllers = InternalChatTransportController.class,
        properties = "app.internal-token=" + InternalChatTransportControllerTest.TOKEN
)
@Import({SecurityConfig.class, JwtAuthenticationFilter.class})
class InternalChatTransportControllerTest {

    static final String TOKEN = "test-only-internal-token-0123456789";
    private static final String PATH = "/api/internal/chat-transport";
    private static final String HEADER = "X-Internal-Token";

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
    @DisplayName("[성공] 내부 토큰으로 현재 채팅 전송 방식을 조회한다 (사용자 로그인 없이).")
    void 내부_토큰으로_현재_전송_방식을_조회한다() throws Exception {
        given(chatTransport.stored()).willReturn(RoomChatTransport.WEBSOCKET);

        mockMvc.perform(get(PATH).header(HEADER, TOKEN))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.transport").value("websocket"));
    }

    @Test
    @DisplayName("[성공] 내부 토큰으로 전송 방식을 바꾼다.")
    void 내부_토큰으로_전송_방식을_바꾼다() throws Exception {
        given(chatTransport.change(RoomChatTransport.POLLING)).willReturn(RoomChatTransport.POLLING);

        mockMvc.perform(put(PATH).header(HEADER, TOKEN)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"transport\":\"polling\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.transport").value("polling"));
        verify(chatTransport).change(RoomChatTransport.POLLING);
    }

    @Test
    @DisplayName("[실패] 토큰이 없거나 틀리면 401이고 값을 바꾸지 않는다.")
    void 토큰이_없거나_틀리면_401이다() throws Exception {
        mockMvc.perform(get(PATH)).andExpect(status().isUnauthorized());
        mockMvc.perform(put(PATH).header(HEADER, "wrong")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"transport\":\"websocket\"}"))
                .andExpect(status().isUnauthorized());
        verify(chatTransport, never()).change(org.mockito.ArgumentMatchers.anyString());
    }

    @Test
    @DisplayName("[실패] 알 수 없는 전송 방식은 400이다.")
    void 알_수_없는_전송_방식은_400이다() throws Exception {
        mockMvc.perform(put(PATH).header(HEADER, TOKEN)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"transport\":\"sse\"}"))
                .andExpect(status().isBadRequest());
        verify(chatTransport, never()).change(org.mockito.ArgumentMatchers.anyString());
    }
}
