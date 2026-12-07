package com.studypals.studypals.modules.room.application.dto.response;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.studypals.studypals.modules.room.domain.Room;
import java.util.List;

// 회원과 무관하게 모든 방을 접속자 수 내림차순으로 담는다. 회원별 필터링(비공개 방 · 코드)은 꺼낸 뒤에 한다.
public record RoomListCache(

        List<RoomSnapshot> rooms
) {

    public record RoomSnapshot(

            Long id,

            String name,

            int max,

            @JsonProperty("private")
            boolean isPrivate,

            String code,

            int count,

            Long ownerId
    ) {

        public boolean isOwner(final Long memberId) {
            return memberId != null && memberId.equals(ownerId);
        }

        public static RoomSnapshot of(final Room room, final int count) {
            return new RoomSnapshot(
                    room.getId(),
                    room.getName(),
                    room.getMaxMembers(),
                    room.isPrivate(),
                    room.getCode(),
                    count,
                    room.getOwnerId()
            );
        }
    }
}
