package com.cinx.user.friend.infrastructure.persistence;

import com.cinx.common.model.BaseEntity;
import com.cinx.user.friend.domain.FriendRequestStatus;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;

/** The generated pending_pair column (V9) is left unmapped: MySQL fills it and its unique key guards the pair. */
@Entity
@Table(name = "friend_request")
@Getter
@Setter
@NoArgsConstructor
class FriendRequestJpaEntity extends BaseEntity {
    @Column(name = "from_user_id", nullable = false)
    private String fromUserId;
    @Column(name = "to_user_id", nullable = false)
    private String toUserId;
    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 20)
    private FriendRequestStatus status;
    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;
    @Column(name = "responded_at")
    private LocalDateTime respondedAt;
}
