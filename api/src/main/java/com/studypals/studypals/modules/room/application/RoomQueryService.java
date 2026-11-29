package com.studypals.studypals.modules.room.application;

import com.studypals.studypals.modules.room.application.dto.response.RoomListResponse;
import com.studypals.studypals.modules.room.application.dto.response.RoomListResponse.RoomListItem;
import com.studypals.studypals.modules.room.domain.Room;
import com.studypals.studypals.modules.room.domain.dao.RoomAccessRepository;
import com.studypals.studypals.modules.room.domain.dao.RoomRepository;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class RoomQueryService {

    private static final int MAX_LIST_SIZE = 50;

    private final RoomRepository roomRepository;
    private final RoomAccessRepository roomAccessRepository;

    private final RoomPresenceService roomPresenceService;

    public RoomListResponse listRooms(final Long memberId) {
        final List<Room> rooms = roomRepository.findAllAccessibleRooms(memberId);
        final Set<Long> allowedRoomIds = roomAccessRepository.findRoomIdsByMemberId(memberId);

        final List<RoomListItem> items = rooms.stream()
                .map(room -> {
                    final int count = roomPresenceService.getActiveMemberCount(room.getId());
                    final boolean includeCode = room.isPrivate() && allowedRoomIds.contains(room.getId());
                    return RoomListItem.of(room, count, includeCode);
                })
                .sorted(Comparator.comparingInt(RoomListItem::count).reversed())
                .limit(MAX_LIST_SIZE)
                .toList();

        return new RoomListResponse(items);
    }
}
