package com.studypals.studypals.modules.room.application.dto.response;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.studypals.studypals.modules.room.domain.Room;

public record RoomResponse(

        RoomItem room
) {

    public record RoomItem(
            Long id,
            String name,
            int max,
            @JsonProperty("private") boolean isPrivate,
            String code,
            @JsonProperty("owner") boolean isOwner,
            Long ownerId
    ) {

        public static RoomItem from(final Room room, final Long memberId) {
            return new RoomItem(
                    room.getId(),
                    room.getName(),
                    room.getMaxMembers(),
                    room.isPrivate(),
                    room.getCode(),
                    room.isOwner(memberId),
                    room.getOwnerId()
            );
        }
    }
}
