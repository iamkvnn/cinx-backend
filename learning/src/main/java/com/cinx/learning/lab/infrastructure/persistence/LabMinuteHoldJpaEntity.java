package com.cinx.learning.lab.infrastructure.persistence;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;

@Entity
@Table(name = "learning_lab_minute_hold")
@Getter @Setter @Builder @NoArgsConstructor @AllArgsConstructor
class LabMinuteHoldJpaEntity {
    @Id @Column(nullable = false) private String sessionId;
    @Column(nullable = false) private String userId;
    @Column(nullable = false) private String periodKey;
    @Column(nullable = false) private long minutes;
    // RESERVED, SETTLED or RELEASED
    @Column(nullable = false) private String status;
    private Long chargedMinutes;
    @Column(nullable = false) private LocalDateTime createdAt;
    private LocalDateTime settledAt;
}
