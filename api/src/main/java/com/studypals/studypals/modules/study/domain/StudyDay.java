package com.studypals.studypals.modules.study.domain;

import com.studypals.studypals.global.base.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import java.time.LocalDate;
import lombok.AccessLevel;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Entity
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class StudyDay extends BaseEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false)
    private Long memberId;

    @Column(nullable = false)
    private LocalDate studyDate;

    @Column(nullable = false)
    private Long totalMs;

    @Builder
    private StudyDay(final Long memberId, final LocalDate studyDate, final Long totalMs) {
        this.memberId = memberId;
        this.studyDate = studyDate;
        this.totalMs = totalMs != null ? totalMs : 0L;
    }

    public void updateTotalMs(final long totalMs) {
        this.totalMs = totalMs;
    }
}
