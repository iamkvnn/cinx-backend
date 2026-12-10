package com.cinx.auth.account.infrastructure.persistence;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;

@Entity
@Table(name = "external_identity")
@Getter
@Setter
@NoArgsConstructor
class ExternalIdentityJpaEntity {
    @Id
    @Column(length = 36)
    private String id;
    @Column(nullable = false, length = 30)
    private String provider;
    @Column(nullable = false)
    private String subject;
    @Column(name = "account_id", nullable = false, length = 36)
    private String accountId;
    @Column(length = 254)
    private String email;
    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;
}
