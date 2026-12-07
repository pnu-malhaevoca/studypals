package com.studypals.studypals.modules.room.application;

import com.studypals.studypals.modules.room.application.convenience.RoomConvenience;
import com.studypals.studypals.modules.room.application.dto.response.RoomListCache;
import com.studypals.studypals.modules.room.application.dto.response.RoomListCache.RoomSnapshot;
import com.studypals.studypals.modules.room.application.dto.response.RoomListResponse;
import com.studypals.studypals.modules.room.application.dto.response.RoomListResponse.RoomListItem;
import com.studypals.studypals.modules.room.domain.dao.RoomAccessRepository;
import com.studypals.studypals.modules.room.domain.dao.RoomRepository;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;

// 트랜잭션을 걸지 않는다. 걸면 캐시가 적중해도 DB 커넥션을 빌리고, 캐시를 다시 만들 때는 방 개수만큼
// Redis를 조회하는 동안 커넥션을 쥐고 있게 된다. 리포지토리 조회는 각자 짧게 커넥션을 쓰고 돌려준다.
@Service
@RequiredArgsConstructor
public class RoomQueryService {

    private static final int MAX_LIST_SIZE = 50;

    private final RoomRepository roomRepository;
    private final RoomAccessRepository roomAccessRepository;

    private final RoomConvenience roomConvenience;

    private final RoomPresenceService roomPresenceService;

    public RoomListResponse listRooms(final Long memberId) {
        final RoomListCache roomList = roomConvenience.getCachedRoomList(this::loadRoomList);
        // 접근 권한은 비공개 방을 거를 때만 필요하므로, 공개 방뿐이면 DB를 조회하지 않는다.
        final boolean hasPrivateRoom = roomList.rooms().stream().anyMatch(RoomSnapshot::isPrivate);
        final Set<Long> allowedRoomIds = hasPrivateRoom
                ? roomAccessRepository.findRoomIdsByMemberId(memberId)
                : Set.of();

        final List<RoomListItem> items = roomList.rooms().stream()
                .filter(room -> !room.isPrivate() || allowedRoomIds.contains(room.id()))
                .limit(MAX_LIST_SIZE)
                .map(room -> RoomListItem.of(room, room.isPrivate() && allowedRoomIds.contains(room.id()), memberId))
                .toList();

        return new RoomListResponse(items);
    }

    // 접속자 수가 같으면 최근에 만든 방이 앞에 오도록 id 내림차순으로 읽은 뒤 안정 정렬한다.
    private RoomListCache loadRoomList() {
        final List<RoomSnapshot> rooms = roomRepository.findAll(Sort.by(Sort.Direction.DESC, "id")).stream()
                .map(room -> RoomSnapshot.of(room, roomPresenceService.getActiveMemberCount(room.getId())))
                .sorted(Comparator.comparingInt(RoomSnapshot::count).reversed())
                .toList();
        return new RoomListCache(rooms);
    }
}
