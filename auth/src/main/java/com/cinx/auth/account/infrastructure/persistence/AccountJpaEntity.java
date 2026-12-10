package com.cinx.auth.account.infrastructure.persistence;

import com.cinx.auth.account.domain.AccountStatus;
import jakarta.persistence.CollectionTable;
import jakarta.persistence.Column;
import jakarta.persistence.ElementCollection;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import org.hibernate.annotations.DynamicUpdate;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;
import java.util.LinkedHashSet;
import java.util.Set;

@Entity
@Table(name = "account")
@DynamicUpdate
@Getter
@Setter
@NoArgsConstructor
class AccountJpaEntity {
    @Id
    @Column(length = 36)
    private String id;
    @Column(nullable = false, length = 254)
    private String email;
    @Column(name = "email_normalized", nullable = false, length = 254)
    private String emailNormalized;
    @Column(name = "display_name", nullable = false, length = 80)
    private String displayName;
    @Column(name = "password_hash")
    private String passwordHash;
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 30)
    private AccountStatus status;
    @Column(name = "failed_login_count", nullable = false)
    private int failedLoginCount;
    @Column(name = "locked_until")
    private LocalDateTime lockedUntil;
    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;
    @Column(name = "verified_at")
    private LocalDateTime verifiedAt;
    @Column(name = "updated_at", nullable = false)
    private LocalDateTime updatedAt;
    @ElementCollection(fetch = FetchType.EAGER)
    @CollectionTable(name = "account_role", joinColumns = @JoinColumn(name = "account_id"))
    @Column(name = "role_code", length = 80)
    private Set<String> roles = new LinkedHashSet<>();
    @Version
    private Long version;
}
