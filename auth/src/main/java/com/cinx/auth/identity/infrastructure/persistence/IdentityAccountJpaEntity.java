package com.cinx.auth.identity.infrastructure.persistence;

import com.cinx.auth.identity.domain.IdentityStatus;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import org.hibernate.annotations.DynamicUpdate;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;

@Entity
@Table(name = "account")
@DynamicUpdate
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class IdentityAccountJpaEntity {
    @Id
    @Column(name = "id", length = 36)
    private String userId;
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 40)
    private IdentityStatus status;
    @Column(name = "changed_at")
    private LocalDateTime changedAt;
    @Column(name = "ban_reason", length = 100)
    private String banReason;
    @Column(name = "ban_details", length = 2000)
    private String banDetails;
    @Column(name = "ban_expires_at")
    private LocalDateTime banExpiresAt;
    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;
    @Column(name = "updated_at", nullable = false)
    private LocalDateTime updatedAt;
    /** The account feature owns the lock version; this view reads it only, and locks with a write lock instead. */
    @Column(name = "version", insertable = false, updatable = false)
    private Long version;
}
