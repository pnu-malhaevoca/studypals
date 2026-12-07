package com.studypals.studypals.modules.room.application.dto.response;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.studypals.studypals.modules.room.domain.Room;

public record RoomInfoCache(

        Long id,

        String name,

        int max,

        @JsonProperty("private")
        boolean isPrivate,

        String code,

        Long ownerId
) {

    public boolean isFull(final int currentCount) {
        return currentCount >= max;
    }

    public boolean isOwner(final Long memberId) {
        return memberId != null && memberId.equals(ownerId);
    }

    public static RoomInfoCache from(final Room room) {
        return new RoomInfoCache(
                room.getId(),
                room.getName(),
                room.getMaxMembers(),
                room.isPrivate(),
                room.getCode(),
                room.getOwnerId()
        );
    }
}
