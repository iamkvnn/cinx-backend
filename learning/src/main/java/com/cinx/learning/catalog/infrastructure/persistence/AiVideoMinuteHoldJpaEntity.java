package com.cinx.learning.catalog.infrastructure.persistence;

import jakarta.persistence.*;
import lombok.*;

import java.time.LocalDateTime;

@Entity
@Table(name = "learning_ai_video_minute_hold")
@Getter @Setter @Builder @NoArgsConstructor @AllArgsConstructor
class AiVideoMinuteHoldJpaEntity {
    @Id @Column(nullable = false) private String buildId;
    @Column(nullable = false) private String userId;
    @Column(nullable = false) private String periodKey;
    @Column(nullable = false) private long minutes;
    // RESERVED, SETTLED or RELEASED
    @Column(nullable = false) private String status;
    private Long chargedMinutes;
    @Column(nullable = false) private LocalDateTime createdAt;
    private LocalDateTime settledAt;
}
