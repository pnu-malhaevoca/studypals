package com.studypals.studypals.modules.planner.domain;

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
public class DailyPlan extends BaseEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false)
    private Long memberId;

    @Column(nullable = false)
    private LocalDate planDate;

    @Column(nullable = false)
    private Integer goalMin;

    @Column(nullable = false, length = 200)
    private String memo;

    @Builder
    private DailyPlan(final Long memberId, final LocalDate planDate, final Integer goalMin, final String memo) {
        this.memberId = memberId;
        this.planDate = planDate;
        this.goalMin = goalMin != null ? goalMin : 120;
        this.memo = memo != null ? memo : "";
    }

    public void updateGoalMin(final int goalMin) {
        this.goalMin = goalMin;
    }

    public void updateMemo(final String memo) {
        this.memo = memo;
    }
}
