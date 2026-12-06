package com.studypals.studypals.modules.room.domain;

import com.studypals.studypals.global.base.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import java.time.LocalDateTime;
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
@SQLDelete(sql = "UPDATE room SET is_deleted = true WHERE id = ?")
public class Room extends BaseEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false)
    private Long ownerId;

    @Column(nullable = false, length = 20)
    private String name;

    @Column(nullable = false)
    private Integer maxMembers;

    @Column(nullable = false)
    private Boolean isPrivate;

    @Column(length = 6)
    private String code;

    @Column(nullable = false)
    private LocalDateTime lastActiveAt;

    @Column(nullable = false)
    private Boolean isDeleted;

    @Builder
    private Room(final Long ownerId, final String name, final Integer maxMembers,
                 final Boolean isPrivate, final String code, final LocalDateTime lastActiveAt) {
        this.ownerId = ownerId;
        this.name = name;
        this.maxMembers = maxMembers;
        this.isPrivate = isPrivate != null ? isPrivate : false;
        this.code = code;
        this.lastActiveAt = lastActiveAt != null ? lastActiveAt : LocalDateTime.now();
        this.isDeleted = false;
    }

    public boolean isPrivate() {
        return Boolean.TRUE.equals(isPrivate);
    }

    public boolean isFull(final int currentCount) {
        return currentCount >= maxMembers;
    }

    public boolean isOwner(final Long memberId) {
        return ownerId.equals(memberId);
    }

    public void update(final String name, final Integer maxMembers) {
        this.name = name;
        this.maxMembers = maxMembers;
    }

    public void updateLastActiveAt(final LocalDateTime lastActiveAt) {
        this.lastActiveAt = lastActiveAt;
    }
}
