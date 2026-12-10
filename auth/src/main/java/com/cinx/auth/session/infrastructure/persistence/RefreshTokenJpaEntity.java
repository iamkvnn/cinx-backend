package com.cinx.auth.session.infrastructure.persistence;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;

@Entity
@Table(name = "refresh_token")
@Getter
@Setter
@NoArgsConstructor
class RefreshTokenJpaEntity {
    @Id
    @Column(length = 64)
    private String hash;
    @Column(name = "session_id", nullable = false, length = 36)
    private String sessionId;
    @Column(name = "issued_at", nullable = false)
    private LocalDateTime issuedAt;
    @Column(name = "used_at")
    private LocalDateTime usedAt;
    @Column(name = "replaced_by", length = 64)
    private String replacedBy;
}
