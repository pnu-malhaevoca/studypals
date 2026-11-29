package com.studypals.studypals.modules.room.application.dto.response;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.studypals.studypals.modules.room.domain.Room;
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
            String code
    ) {

        public static RoomListItem of(final Room room, final int count, final boolean includeCode) {
            return new RoomListItem(
                    room.getId(),
                    room.getName(),
                    room.getMaxMembers(),
                    room.isPrivate(),
                    count,
                    includeCode ? room.getCode() : null
            );
        }
    }
}
