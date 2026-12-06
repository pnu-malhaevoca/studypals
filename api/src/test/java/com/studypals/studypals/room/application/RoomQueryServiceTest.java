package com.studypals.studypals.room.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import com.studypals.studypals.modules.room.application.RoomPresenceService;
import com.studypals.studypals.modules.room.application.RoomQueryService;
import com.studypals.studypals.modules.room.application.convenience.RoomConvenience;
import com.studypals.studypals.modules.room.application.dto.response.RoomListCache;
import com.studypals.studypals.modules.room.application.dto.response.RoomListCache.RoomSnapshot;
import com.studypals.studypals.modules.room.application.dto.response.RoomListResponse;
import com.studypals.studypals.modules.room.application.dto.response.RoomListResponse.RoomListItem;
import com.studypals.studypals.modules.room.domain.dao.RoomAccessRepository;
import com.studypals.studypals.modules.room.domain.dao.RoomRepository;
import com.studypals.studypals.room.RoomFixture;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.function.Supplier;
import java.util.stream.LongStream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.Sort;

@ExtendWith(MockitoExtension.class)
class RoomQueryServiceTest {

    @InjectMocks
    private RoomQueryService roomQueryService;

    @Mock
    private RoomRepository roomRepository;

    @Mock
    private RoomAccessRepository roomAccessRepository;

    @Mock
    private RoomConvenience roomConvenience;

    @Mock
    private RoomPresenceService roomPresenceService;

    @Test
    @DisplayName("[성공] 방 목록에서 내가 만든 방만 방장 여부가 true이다.")
    void 방_목록에서_내가_만든_방만_방장_여부가_true이다() {
        final RoomListCache cached = new RoomListCache(List.of(
                new RoomSnapshot(2L, "남의 스터디", 4, false, null, 3, 1L),
                new RoomSnapshot(1L, "내 스터디", 6, false, null, 0, 7L)
        ));
        given(roomConvenience.getCachedRoomList(any())).willReturn(cached);

        final RoomListResponse response = roomQueryService.listRooms(7L);

        assertThat(response.rooms())
                .extracting(RoomListItem::id, RoomListItem::isOwner)
                .containsExactly(tuple(2L, false), tuple(1L, true));
    }

    @Test
    @DisplayName("[성공] 방 목록 캐시가 있으면 방과 접속자 수를 다시 조회하지 않는다.")
    void 방_목록_캐시가_있으면_방과_접속자_수를_다시_조회하지_않는다() {
        final RoomListCache cached = new RoomListCache(List.of(
                new RoomSnapshot(1L, "알고리즘 스터디", 4, false, null, 2, 1L)
        ));
        given(roomConvenience.getCachedRoomList(any())).willReturn(cached);

        final RoomListResponse response = roomQueryService.listRooms(7L);

        assertThat(response.rooms()).extracting(RoomListItem::id).containsExactly(1L);
        verify(roomRepository, never()).findAll(any(Sort.class));
        verify(roomPresenceService, never()).getActiveMemberCount(any());
    }

    @Test
    @DisplayName("[성공] 공개 방만 있으면 회원 접근 권한을 조회하지 않는다.")
    void 공개_방만_있으면_회원_접근_권한을_조회하지_않는다() {
        final RoomListCache cached = new RoomListCache(List.of(
                new RoomSnapshot(2L, "알고리즘 스터디", 4, false, null, 3, 1L),
                new RoomSnapshot(1L, "운영체제 스터디", 6, false, null, 0, 1L)
        ));
        given(roomConvenience.getCachedRoomList(any())).willReturn(cached);

        final RoomListResponse response = roomQueryService.listRooms(7L);

        assertThat(response.rooms()).extracting(RoomListItem::id).containsExactly(2L, 1L);
        verify(roomAccessRepository, never()).findRoomIdsByMemberId(any());
    }

    @Test
    @DisplayName("[성공] 비공개 방은 접근 권한이 있는 회원에게만 코드와 함께 보인다.")
    void 비공개_방은_접근_권한이_있는_회원에게만_코드와_함께_보인다() {
        final RoomListCache cached = new RoomListCache(List.of(
                new RoomSnapshot(3L, "남의 비밀 스터디", 6, true, "ZZZ999", 5, 1L),
                new RoomSnapshot(2L, "알고리즘 스터디", 4, false, null, 3, 1L),
                new RoomSnapshot(1L, "내 비밀 스터디", 6, true, "ABC123", 1, 1L)
        ));
        given(roomConvenience.getCachedRoomList(any())).willReturn(cached);
        given(roomAccessRepository.findRoomIdsByMemberId(7L)).willReturn(Set.of(1L));

        final RoomListResponse response = roomQueryService.listRooms(7L);

        assertThat(response.rooms())
                .extracting(RoomListItem::id, RoomListItem::isPrivate, RoomListItem::count, RoomListItem::code)
                .containsExactly(
                        tuple(2L, false, 3, null),
                        tuple(1L, true, 1, "ABC123")
                );
    }

    @Test
    @DisplayName("[성공] 방 목록 캐시가 없으면 전체 방을 접속자 수 내림차순으로 만들고, 같은 수면 최근 방이 앞에 온다.")
    void 방_목록_캐시가_없으면_전체_방을_접속자_수_내림차순으로_만들고_같은_수면_최근_방이_앞에_온다() {
        given(roomConvenience.getCachedRoomList(any()))
                .willAnswer(invocation -> invocation.<Supplier<RoomListCache>>getArgument(0).get());
        given(roomRepository.findAll(Sort.by(Sort.Direction.DESC, "id"))).willReturn(List.of(
                RoomFixture.createPrivateRoom(3L, 1L, "ABC123"),
                RoomFixture.createPublicRoom(2L, 1L),
                RoomFixture.createPublicRoom(1L, 1L)
        ));
        given(roomPresenceService.getActiveMemberCount(3L)).willReturn(0);
        given(roomPresenceService.getActiveMemberCount(2L)).willReturn(0);
        given(roomPresenceService.getActiveMemberCount(1L)).willReturn(2);
        given(roomAccessRepository.findRoomIdsByMemberId(7L)).willReturn(Set.of(3L));

        final RoomListResponse response = roomQueryService.listRooms(7L);

        assertThat(response.rooms())
                .extracting(RoomListItem::id, RoomListItem::isPrivate, RoomListItem::count, RoomListItem::code)
                .containsExactly(
                        tuple(1L, false, 2, null),
                        tuple(3L, true, 0, "ABC123"),
                        tuple(2L, false, 0, null)
                );
    }

    @Test
    @DisplayName("[성공] 볼 수 없는 비공개 방은 최대 50개 제한에 포함되지 않는다.")
    void 볼_수_없는_비공개_방은_최대_50개_제한에_포함되지_않는다() {
        final List<RoomSnapshot> rooms = new ArrayList<>();
        rooms.add(new RoomSnapshot(100L, "남의 비밀 스터디", 6, true, "ZZZ999", 8, 1L));
        LongStream.rangeClosed(1, 60)
                .mapToObj(id -> new RoomSnapshot(id, "공개 스터디", 4, false, null, 0, 1L))
                .forEach(rooms::add);
        given(roomConvenience.getCachedRoomList(any())).willReturn(new RoomListCache(rooms));
        given(roomAccessRepository.findRoomIdsByMemberId(7L)).willReturn(Set.of());

        final RoomListResponse response = roomQueryService.listRooms(7L);

        assertThat(response.rooms()).hasSize(50);
        assertThat(response.rooms()).extracting(RoomListItem::id).doesNotContain(100L);
    }
}
