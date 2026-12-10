package com.cinx.auth.session.infrastructure.persistence;

import com.cinx.auth.session.domain.MfaChallenge;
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
@Table(name = "mfa_challenge")
@Getter
@Setter
@NoArgsConstructor
class MfaChallengeJpaEntity {
    @Id
    @Column(length = 64)
    private String hash;
    @Column(name = "account_id", nullable = false, length = 36)
    private String accountId;
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 30)
    private MfaChallenge.Kind kind;
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private Client client;
    @Column(name = "device_name", length = 120)
    private String deviceName;
    @Column(name = "first_factor", nullable = false, length = 20)
    private String firstFactor;
    @Column(nullable = false)
    private int attempts;
    @Column(name = "expires_at", nullable = false)
    private LocalDateTime expiresAt;
    @Column(name = "consumed_at")
    private LocalDateTime consumedAt;
    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;
}
