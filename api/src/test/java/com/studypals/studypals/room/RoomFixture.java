package com.studypals.studypals.room;

import com.studypals.studypals.modules.room.domain.Room;
import java.time.LocalDateTime;
import org.springframework.test.util.ReflectionTestUtils;

public class RoomFixture {

    public static Room createPublicRoom(final Long ownerId) {
        return Room.builder()
                .ownerId(ownerId)
                .name("알고리즘 스터디")
                .maxMembers(4)
                .isPrivate(false)
                .code(null)
                .lastActiveAt(LocalDateTime.now())
                .build();
    }

    public static Room createPublicRoom(final Long roomId, final Long ownerId) {
        final Room room = createPublicRoom(ownerId);
        ReflectionTestUtils.setField(room, "id", roomId);
        return room;
    }

    public static Room createPrivateRoom(final Long ownerId, final String code) {
        return Room.builder()
                .ownerId(ownerId)
                .name("비밀 스터디")
                .maxMembers(6)
                .isPrivate(true)
                .code(code)
                .lastActiveAt(LocalDateTime.now())
                .build();
    }

    // 저장소에서 꺼낸 방처럼 id가 있는 방이 필요할 때 쓴다 (id는 DB가 발급하므로 builder로 넣을 수 없다).
    public static Room createPrivateRoom(final Long roomId, final Long ownerId, final String code) {
        final Room room = createPrivateRoom(ownerId, code);
        ReflectionTestUtils.setField(room, "id", roomId);
        return room;
    }
}
