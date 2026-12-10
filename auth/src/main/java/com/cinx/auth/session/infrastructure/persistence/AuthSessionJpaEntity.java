package com.cinx.auth.session.infrastructure.persistence;

import com.cinx.auth.shared.domain.Client;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;

@Entity
@Table(name = "auth_session")
@Getter
@Setter
@NoArgsConstructor
class AuthSessionJpaEntity {
    @Id
    @Column(length = 36)
    private String id;
    @Column(name = "account_id", nullable = false, length = 36)
    private String accountId;
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private Client client;
    @Column(name = "device_name", length = 120)
    private String deviceName;
    @Column(nullable = false, length = 40)
    private String acr;
    /** Comma-separated amr values. */
    @Column(nullable = false, length = 80)
    private String amr;
    @Column(name = "auth_time", nullable = false)
    private LocalDateTime authTime;
    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;
    @Column(name = "last_used_at", nullable = false)
    private LocalDateTime lastUsedAt;
    @Column(name = "idle_expires_at", nullable = false)
    private LocalDateTime idleExpiresAt;
    @Column(name = "revoked_at")
    private LocalDateTime revokedAt;
}
