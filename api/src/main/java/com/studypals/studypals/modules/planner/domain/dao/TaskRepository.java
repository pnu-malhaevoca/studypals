package com.studypals.studypals.modules.planner.domain.dao;

import com.studypals.studypals.modules.planner.domain.Task;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface TaskRepository extends JpaRepository<Task, Long> {

    @Query("SELECT t FROM Task t JOIN FETCH t.subject WHERE t.memberId = :memberId ORDER BY t.id ASC")
    List<Task> findAllByMemberIdOrderByIdAsc(@Param("memberId") final Long memberId);

    Optional<Task> findByIdAndMemberId(final Long id, final Long memberId);

    long countByMemberId(final Long memberId);

    List<Task> findAllBySubjectId(final Long subjectId);

    @Modifying(clearAutomatically = true)
    @Query("UPDATE Task t SET t.isDeleted = true, t.updatedAt = CURRENT_TIMESTAMP WHERE t.subject.id = :subjectId")
    void softDeleteAllBySubjectId(@Param("subjectId") final Long subjectId);

    List<Task> findAllByMemberIdAndDoneAtBetween(final Long memberId,
                                                 final LocalDate startDate,
                                                 final LocalDate endDate);
}
