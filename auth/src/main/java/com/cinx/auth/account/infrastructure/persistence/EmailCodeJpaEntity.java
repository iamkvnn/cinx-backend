package com.cinx.auth.account.infrastructure.persistence;

import com.cinx.auth.account.domain.EmailCodePurpose;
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
@Table(name = "email_code")
@Getter
@Setter
@NoArgsConstructor
class EmailCodeJpaEntity {
    @Id
    @Column(length = 36)
    private String id;
    @Column(name = "account_id", nullable = false, length = 36)
    private String accountId;
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 30)
    private EmailCodePurpose purpose;
    @Column(name = "code_hash", nullable = false, length = 64)
    private String codeHash;
    @Column(name = "expires_at", nullable = false)
    private LocalDateTime expiresAt;
    @Column(nullable = false)
    private int attempts;
    @Column(name = "consumed_at")
    private LocalDateTime consumedAt;
    @Column(name = "last_sent_at", nullable = false)
    private LocalDateTime lastSentAt;
    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;
}
