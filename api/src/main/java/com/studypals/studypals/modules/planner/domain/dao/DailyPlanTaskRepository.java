package com.studypals.studypals.modules.planner.domain.dao;

import com.studypals.studypals.modules.planner.domain.DailyPlanTask;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface DailyPlanTaskRepository extends JpaRepository<DailyPlanTask, Long> {

    @Query("SELECT dpt FROM DailyPlanTask dpt JOIN FETCH dpt.task WHERE dpt.dailyPlan.id = :dailyPlanId ORDER BY dpt.itemOrder ASC")
    List<DailyPlanTask> findAllByDailyPlanIdOrderByItemOrderAsc(@Param("dailyPlanId") final Long dailyPlanId);

    @Query("SELECT dpt FROM DailyPlanTask dpt WHERE dpt.dailyPlan.id IN :dailyPlanIds")
    List<DailyPlanTask> findAllByDailyPlanIdIn(@Param("dailyPlanIds") final List<Long> dailyPlanIds);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("DELETE FROM DailyPlanTask dpt WHERE dpt.dailyPlan.id = :dailyPlanId")
    void deleteAllByDailyPlanId(@Param("dailyPlanId") final Long dailyPlanId);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("DELETE FROM DailyPlanTask dpt WHERE dpt.dailyPlan.id = :dailyPlanId AND dpt.task.id = :taskId")
    void deleteAllByDailyPlanIdAndTaskId(@Param("dailyPlanId") final Long dailyPlanId,
                                         @Param("taskId") final Long taskId);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("DELETE FROM DailyPlanTask dpt WHERE dpt.dailyPlan.id = :dailyPlanId AND dpt.task.id IN :taskIds")
    void deleteAllByDailyPlanIdAndTaskIdIn(@Param("dailyPlanId") final Long dailyPlanId,
                                           @Param("taskIds") final List<Long> taskIds);
}
