package com.studypals.studypals.modules.study.domain.dao;

import com.studypals.studypals.modules.study.domain.StudyDay;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface StudyDayRepository extends JpaRepository<StudyDay, Long> {

    Optional<StudyDay> findByMemberIdAndStudyDate(final Long memberId, final LocalDate studyDate);

    List<StudyDay> findAllByMemberIdAndStudyDateBetween(final Long memberId,
                                                        final LocalDate startDate,
                                                        final LocalDate endDate);

    @Modifying
    @Query(value = """
            INSERT INTO study_day (member_id, study_date, total_ms, created_at, updated_at)
            VALUES (:memberId, :studyDate, :totalMs, NOW(), NOW())
            ON CONFLICT (member_id, study_date)
            DO UPDATE SET total_ms = EXCLUDED.total_ms, updated_at = NOW()
            """, nativeQuery = true)
    void upsert(@Param("memberId") final Long memberId,
                @Param("studyDate") final LocalDate studyDate,
                @Param("totalMs") final long totalMs);
}
