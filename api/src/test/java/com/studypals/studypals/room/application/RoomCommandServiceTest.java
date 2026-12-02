package com.studypals.studypals.room.application;

import static com.studypals.studypals.modules.room.exception.RoomExceptionType.INVALID_MAX_MEMBERS;
import static com.studypals.studypals.modules.room.exception.RoomExceptionType.JOIN_CODE_RATE_LIMITED;
import static com.studypals.studypals.modules.room.exception.RoomExceptionType.NOT_FOUND_ROOM_BY_CODE;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.verify;

import com.studypals.studypals.global.util.RateLimitRedisUtil;
import com.studypals.studypals.modules.room.application.RoomCommandService;
import com.studypals.studypals.modules.room.application.convenience.RoomConvenience;
import com.studypals.studypals.modules.room.application.dto.request.JoinByCodeRequest;
import com.studypals.studypals.modules.room.application.dto.request.RoomCreateRequest;
import com.studypals.studypals.modules.room.application.dto.response.RoomResponse;
import com.studypals.studypals.modules.room.domain.Room;
import com.studypals.studypals.modules.room.domain.RoomAccess;
import com.studypals.studypals.modules.room.domain.dao.RoomAccessRepository;
import com.studypals.studypals.modules.room.domain.dao.RoomRepository;
import com.studypals.studypals.modules.room.exception.RoomException;
import com.studypals.studypals.room.RoomFixture;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class RoomCommandServiceTest {

    @InjectMocks
    private RoomCommandService roomCommandService;

    @Mock
    private RoomRepository roomRepository;

    @Mock
    private RoomAccessRepository roomAccessRepository;

    @Mock
    private RoomConvenience roomConvenience;

    @Mock
    private RateLimitRedisUtil rateLimitRedisUtil;

    @Test
    @DisplayName("[성공] 비공개 방 생성 시 6자리 코드가 발급되고 방 정보와 권한이 캐시된다.")
    void 비공개_방_생성_시_6자리_코드가_발급되고_방_정보와_권한이_캐시된다() {
        final Long ownerId = 1L;
        final RoomCreateRequest request = new RoomCreateRequest("비밀 스터디", 6, true);
        final Room saved = RoomFixture.createPrivateRoom(ownerId, "ABC123");
        given(roomRepository.existsByCode(any())).willReturn(false);
        given(roomRepository.save(any(Room.class))).willReturn(saved);

        final RoomResponse response = roomCommandService.createRoom(ownerId, request);

        assertThat(response.room().isPrivate()).isTrue();
        assertThat(response.room().code()).isEqualTo("ABC123");
        verify(roomAccessRepository).save(any(RoomAccess.class));
        verify(roomConvenience).cacheRoom(saved);
    }

    @Test
    @DisplayName("[성공] 방을 만들면 방 목록 캐시를 지운다.")
    void 방을_만들면_방_목록_캐시를_지운다() {
        final RoomCreateRequest request = new RoomCreateRequest("알고리즘 스터디", 4, false);
        given(roomRepository.save(any(Room.class))).willReturn(RoomFixture.createPublicRoom(1L));

        roomCommandService.createRoom(1L, request);

        verify(roomConvenience).evictRoomListCache();
    }

    @Test
    @DisplayName("[실패] 방 정원이 4, 6, 8명이 아니면 예외가 발생한다.")
    void 방_정원이_4_6_8명이_아니면_예외가_발생한다() {
        final RoomCreateRequest request = new RoomCreateRequest("잘못된 방", 5, false);

        assertThatThrownBy(() -> roomCommandService.createRoom(1L, request))
                .isInstanceOf(RoomException.class)
                .hasMessage(INVALID_MAX_MEMBERS.errorMessage());
    }

    @Test
    @DisplayName("[성공] 올바른 방 코드로 입장하면 접근 권한이 저장되고 캐시에 추가된다.")
    void 올바른_방_코드로_입장하면_접근_권한이_저장되고_캐시에_추가된다() {
        final Long memberId = 2L;
        final Room room = RoomFixture.createPrivateRoom(10L, 1L, "ABC123");
        given(rateLimitRedisUtil.isRateLimited(anyString(), anyLong(), anyLong())).willReturn(false);
        given(roomRepository.findByCode("ABC123")).willReturn(Optional.of(room));
        given(roomAccessRepository.existsByRoomIdAndMemberId(room.getId(), memberId)).willReturn(false);

        final Map<String, Long> result = roomCommandService.joinByCode(memberId, new JoinByCodeRequest("abc123"));

        assertThat(result).containsEntry("roomId", 10L);
        verify(roomAccessRepository).save(any(RoomAccess.class));
        verify(roomConvenience).addAllowedMemberCache(room.getId(), memberId);
    }

    @Test
    @DisplayName("[실패] 코드 입력 횟수 제한을 초과하면 예외가 발생한다.")
    void 코드_입력_횟수_제한을_초과하면_예외가_발생한다() {
        given(rateLimitRedisUtil.isRateLimited(anyString(), anyLong(), anyLong())).willReturn(true);

        assertThatThrownBy(() -> roomCommandService.joinByCode(1L, new JoinByCodeRequest("ABC123")))
                .isInstanceOf(RoomException.class)
                .hasMessage(JOIN_CODE_RATE_LIMITED.errorMessage());
    }

    @Test
    @DisplayName("[실패] 존재하지 않는 방 코드면 예외가 발생한다.")
    void 존재하지_않는_방_코드면_예외가_발생한다() {
        given(rateLimitRedisUtil.isRateLimited(anyString(), anyLong(), anyLong())).willReturn(false);
        given(roomRepository.findByCode("ZZZ999")).willReturn(Optional.empty());

        assertThatThrownBy(() -> roomCommandService.joinByCode(1L, new JoinByCodeRequest("ZZZ999")))
                .isInstanceOf(RoomException.class)
                .hasMessage(NOT_FOUND_ROOM_BY_CODE.errorMessage());
    }
}
