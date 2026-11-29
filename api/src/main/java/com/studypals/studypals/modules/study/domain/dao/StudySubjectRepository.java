package com.studypals.studypals.modules.study.domain.dao;

import com.studypals.studypals.modules.study.domain.StudySubject;
import java.time.LocalDate;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface StudySubjectRepository extends JpaRepository<StudySubject, Long> {

    List<StudySubject> findAllByMemberIdAndStudyDate(final Long memberId, final LocalDate studyDate);

    @Modifying
    @Query(value = """
            INSERT INTO study_subject (member_id, study_date, subject_id, ms, created_at, updated_at)
            VALUES (:memberId, :studyDate, :subjectId, :ms, NOW(), NOW())
            ON CONFLICT (member_id, study_date, subject_id)
            DO UPDATE SET ms = EXCLUDED.ms, updated_at = NOW()
            """, nativeQuery = true)
    void upsert(@Param("memberId") final Long memberId,
                @Param("studyDate") final LocalDate studyDate,
                @Param("subjectId") final long subjectId,
                @Param("ms") final long ms);
}
