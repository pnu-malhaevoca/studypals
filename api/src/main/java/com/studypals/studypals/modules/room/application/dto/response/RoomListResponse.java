package com.studypals.studypals.modules.room.application.dto.response;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.studypals.studypals.modules.room.application.dto.response.RoomListCache.RoomSnapshot;
import java.util.List;

public record RoomListResponse(

        List<RoomListItem> rooms
) {

    public record RoomListItem(
            Long id,
            String name,
            int max,
            @JsonProperty("private") boolean isPrivate,
            int count,
            String code,
            @JsonProperty("owner") boolean isOwner
    ) {

        public static RoomListItem of(final RoomSnapshot room, final boolean includeCode, final Long memberId) {
            return new RoomListItem(
                    room.id(),
                    room.name(),
                    room.max(),
                    room.isPrivate(),
                    room.count(),
                    includeCode ? room.code() : null,
                    room.isOwner(memberId)
            );
        }
    }
}
