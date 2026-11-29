package com.studypals.studypals.modules.room.domain.dao;

import com.studypals.studypals.modules.room.domain.RoomAccess;
import java.util.Set;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface RoomAccessRepository extends JpaRepository<RoomAccess, Long> {

    boolean existsByRoomIdAndMemberId(final Long roomId, final Long memberId);

    @Query("SELECT ra.room.id FROM RoomAccess ra WHERE ra.memberId = :memberId")
    Set<Long> findRoomIdsByMemberId(@Param("memberId") final Long memberId);

    @Modifying(clearAutomatically = true)
    @Query("DELETE FROM RoomAccess ra WHERE ra.room.id = :roomId")
    void deleteAllByRoomId(@Param("roomId") final Long roomId);
}
