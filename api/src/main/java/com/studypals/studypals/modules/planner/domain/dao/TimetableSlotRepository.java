package com.studypals.studypals.modules.planner.domain.dao;

import com.studypals.studypals.modules.planner.domain.TimetableSlot;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface TimetableSlotRepository extends JpaRepository<TimetableSlot, Long> {

    List<TimetableSlot> findAllByDailyPlanIdOrderBySlotAsc(final Long dailyPlanId);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("DELETE FROM TimetableSlot ts WHERE ts.dailyPlan.id = :dailyPlanId")
    void deleteAllByDailyPlanId(@Param("dailyPlanId") final Long dailyPlanId);
}
