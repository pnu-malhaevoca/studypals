package com.studypals.studypals.modules.planner.domain;

import com.studypals.studypals.global.base.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.LocalDate;
import lombok.AccessLevel;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Entity
@Table(name = "d_day")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class DDay extends BaseEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, unique = true)
    private Long memberId;

    @Column(nullable = false, length = 20)
    private String title;

    @Column(nullable = false)
    private LocalDate targetDate;

    @Builder
    private DDay(final Long memberId, final String title, final LocalDate targetDate) {
        this.memberId = memberId;
        this.title = title;
        this.targetDate = targetDate;
    }

    public void update(final String title, final LocalDate targetDate) {
        this.title = title;
        this.targetDate = targetDate;
    }
}
