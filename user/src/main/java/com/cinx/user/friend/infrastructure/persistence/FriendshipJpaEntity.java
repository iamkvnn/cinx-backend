package com.cinx.user.friend.infrastructure.persistence;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.io.Serializable;
import java.time.LocalDateTime;

@Entity
@Table(name = "friendship")
@IdClass(FriendshipJpaEntity.Key.class)
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
class FriendshipJpaEntity {
    @Id
    @Column(name = "user_low", nullable = false)
    private String userLow;
    @Id
    @Column(name = "user_high", nullable = false)
    private String userHigh;
    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;

    @NoArgsConstructor
    @AllArgsConstructor
    @EqualsAndHashCode
    public static class Key implements Serializable {
        private String userLow;
        private String userHigh;
    }
}
