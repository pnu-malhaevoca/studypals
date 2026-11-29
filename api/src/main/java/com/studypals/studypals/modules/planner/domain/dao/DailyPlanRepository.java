package com.studypals.studypals.modules.planner.domain.dao;

import com.studypals.studypals.modules.planner.domain.DailyPlan;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

public interface DailyPlanRepository extends JpaRepository<DailyPlan, Long> {

    Optional<DailyPlan> findByMemberIdAndPlanDate(final Long memberId, final LocalDate planDate);

    List<DailyPlan> findAllByMemberIdAndPlanDateBetween(final Long memberId,
                                                        final LocalDate startDate,
                                                        final LocalDate endDate);
}
