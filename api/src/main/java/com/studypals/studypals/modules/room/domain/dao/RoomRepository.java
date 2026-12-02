package com.studypals.studypals.modules.room.domain.dao;

import com.studypals.studypals.modules.room.domain.Room;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface RoomRepository extends JpaRepository<Room, Long> {

    Optional<Room> findByCode(final String code);

    boolean existsByCode(final String code);

    List<Room> findAllByLastActiveAtBefore(final LocalDateTime threshold);

    @Modifying(clearAutomatically = true)
    @Query("UPDATE Room r SET r.lastActiveAt = :lastActiveAt, r.updatedAt = CURRENT_TIMESTAMP WHERE r.id = :roomId")
    void updateLastActiveAt(@Param("roomId") final Long roomId,
                            @Param("lastActiveAt") final LocalDateTime lastActiveAt);
}
