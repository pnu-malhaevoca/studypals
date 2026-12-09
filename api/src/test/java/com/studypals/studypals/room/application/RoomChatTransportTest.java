package com.studypals.studypals.room.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import com.studypals.studypals.modules.room.application.RoomChatTransport;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

@ExtendWith(MockitoExtension.class)
class RoomChatTransportTest {

    private RoomChatTransport chatTransport;

    @Mock
    private RedisTemplate<String, String> redisTemplate;

    @Mock
    private ValueOperations<String, String> valueOperations;

    @BeforeEach
    void setUp() {
        chatTransport = new RoomChatTransport(redisTemplate);
        // 전환 테스트는 캐시만 보고 Redis를 다시 읽지 않으므로 lenient로 둔다.
        lenient().when(redisTemplate.opsForValue()).thenReturn(valueOperations);
    }

    @Test
    @DisplayName("[성공] 값이 없으면 폴링이다 (머지만으로는 동작이 바뀌지 않는다).")
    void 값이_없으면_폴링이다() {
        given(valueOperations.get(RoomChatTransport.KEY)).willReturn(null);

        assertThat(chatTransport.current()).isEqualTo(RoomChatTransport.POLLING);
        assertThat(chatTransport.isWebSocket()).isFalse();
    }

    @Test
    @DisplayName("[성공] websocket으로 설정하면 웹소켓이다.")
    void websocket으로_설정하면_웹소켓이다() {
        given(valueOperations.get(RoomChatTransport.KEY)).willReturn("websocket");

        assertThat(chatTransport.current()).isEqualTo(RoomChatTransport.WEBSOCKET);
        assertThat(chatTransport.isWebSocket()).isTrue();
    }

    @Test
    @DisplayName("[성공] 알 수 없는 값은 폴링이다.")
    void 알_수_없는_값은_폴링이다() {
        given(valueOperations.get(RoomChatTransport.KEY)).willReturn("sse");

        assertThat(chatTransport.current()).isEqualTo(RoomChatTransport.POLLING);
    }

    @Test
    @DisplayName("[성공] 1초 안에는 Redis를 다시 읽지 않는다.")
    void 짧은_시간_안에는_Redis를_다시_읽지_않는다() {
        given(valueOperations.get(RoomChatTransport.KEY)).willReturn("websocket");

        chatTransport.current();
        chatTransport.current();
        chatTransport.current();

        verify(valueOperations, times(1)).get(RoomChatTransport.KEY);
    }

    @Test
    @DisplayName("[성공] Redis 오류가 나면 직전 값을 유지하고, 오류 중에도 매번 Redis를 기다리지 않는다.")
    void Redis_오류가_나면_직전_값을_유지하고_매번_기다리지_않는다() {
        given(valueOperations.get(RoomChatTransport.KEY)).willThrow(new IllegalStateException("redis down"));

        assertThat(chatTransport.current()).isEqualTo(RoomChatTransport.POLLING);
        assertThat(chatTransport.current()).isEqualTo(RoomChatTransport.POLLING);
        assertThat(chatTransport.current()).isEqualTo(RoomChatTransport.POLLING);

        verify(valueOperations, times(1)).get(RoomChatTransport.KEY);
    }

    @Test
    @DisplayName("[성공] 웹소켓으로 바꾸면 값을 저장하고, 이 파드는 바로 웹소켓을 따른다.")
    void 웹소켓으로_바꾸면_값을_저장한다() {
        assertThat(chatTransport.change(RoomChatTransport.WEBSOCKET)).isEqualTo(RoomChatTransport.WEBSOCKET);

        verify(valueOperations).set(RoomChatTransport.KEY, RoomChatTransport.WEBSOCKET);
        assertThat(chatTransport.current()).isEqualTo(RoomChatTransport.WEBSOCKET);
    }

    @Test
    @DisplayName("[성공] 폴링으로 바꾸면 키를 지워 기본값으로 되돌린다.")
    void 폴링으로_바꾸면_키를_지운다() {
        chatTransport.change(RoomChatTransport.POLLING);

        verify(redisTemplate).delete(RoomChatTransport.KEY);
        assertThat(chatTransport.current()).isEqualTo(RoomChatTransport.POLLING);
    }

    @Test
    @DisplayName("[성공] 저장된 값 조회는 캐시를 거치지 않는다.")
    void 저장된_값_조회는_캐시를_거치지_않는다() {
        given(valueOperations.get(RoomChatTransport.KEY)).willReturn(RoomChatTransport.WEBSOCKET, (String) null);

        assertThat(chatTransport.stored()).isEqualTo(RoomChatTransport.WEBSOCKET);
        assertThat(chatTransport.stored()).isEqualTo(RoomChatTransport.POLLING);
    }
}
