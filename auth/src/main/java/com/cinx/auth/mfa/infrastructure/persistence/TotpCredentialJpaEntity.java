package com.cinx.auth.mfa.infrastructure.persistence;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;

@Entity
@Table(name = "totp_credential")
@Getter
@Setter
@NoArgsConstructor
class TotpCredentialJpaEntity {
    @Id
    @Column(name = "account_id", length = 36)
    private String accountId;
    @Column(nullable = false)
    private String secret;
    @Column(name = "confirmed_at")
    private LocalDateTime confirmedAt;
    @Column(name = "last_used_step")
    private Long lastUsedStep;
    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;
}
