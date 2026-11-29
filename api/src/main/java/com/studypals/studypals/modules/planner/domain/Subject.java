package com.studypals.studypals.modules.planner.domain;

import com.studypals.studypals.global.base.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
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
@SQLDelete(sql = "UPDATE subject SET is_deleted = true WHERE id = ?")
public class Subject extends BaseEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false)
    private Long memberId;

    @Column(nullable = false, length = 20)
    private String name;

    @Column(nullable = false, length = 7)
    private String color;

    @Column(nullable = false)
    private Boolean isDeleted;

    @Builder
    private Subject(final Long memberId, final String name, final String color) {
        this.memberId = memberId;
        this.name = name;
        this.color = color;
        this.isDeleted = false;
    }

    public void updateName(final String name) {
        this.name = name;
    }

    public void updateColor(final String color) {
        this.color = color;
    }
}
