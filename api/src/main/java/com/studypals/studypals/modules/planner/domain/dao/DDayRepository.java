package com.studypals.studypals.modules.planner.domain.dao;

import com.studypals.studypals.modules.planner.domain.DDay;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

public interface DDayRepository extends JpaRepository<DDay, Long> {

    Optional<DDay> findByMemberId(final Long memberId);

    void deleteByMemberId(final Long memberId);
}
