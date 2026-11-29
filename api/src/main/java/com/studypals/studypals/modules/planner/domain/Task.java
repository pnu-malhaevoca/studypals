package com.studypals.studypals.modules.planner.domain;

import com.studypals.studypals.global.base.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import java.time.LocalDate;
import lombok.AccessLevel;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.SQLDelete;
import org.hibernate.annotations.SQLRestriction;

@Entity
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@SQLRestriction("is_deleted = false")
@SQLDelete(sql = "UPDATE task SET is_deleted = true WHERE id = ?")
public class Task extends BaseEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false)
    private Long memberId;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "subject_id", nullable = false)
    private Subject subject;

    @Column(nullable = false, length = 50)
    private String title;

    @Column(nullable = false)
    private Boolean isDone;

    private LocalDate doneAt;

    @Column(nullable = false)
    private Boolean isDeleted;

    @Builder
    private Task(final Long memberId, final Subject subject, final String title) {
        this.memberId = memberId;
        this.subject = subject;
        this.title = title;
        this.isDone = false;
        this.doneAt = null;
        this.isDeleted = false;
    }

    public boolean isDone() {
        return Boolean.TRUE.equals(isDone);
    }

    public void updateTitle(final String title) {
        this.title = title;
    }

    public void updateDone(final boolean done, final LocalDate today) {
        this.isDone = done;
        this.doneAt = done ? today : null;
    }
}
