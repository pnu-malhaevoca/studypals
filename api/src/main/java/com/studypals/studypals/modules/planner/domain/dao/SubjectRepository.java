package com.studypals.studypals.modules.planner.domain.dao;

import com.studypals.studypals.modules.planner.domain.Subject;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

public interface SubjectRepository extends JpaRepository<Subject, Long> {

    List<Subject> findAllByMemberIdOrderByIdAsc(final Long memberId);

    Optional<Subject> findByIdAndMemberId(final Long id, final Long memberId);

    long countByMemberId(final Long memberId);
}
