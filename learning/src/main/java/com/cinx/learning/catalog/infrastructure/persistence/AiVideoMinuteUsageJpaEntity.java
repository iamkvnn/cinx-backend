package com.cinx.learning.catalog.infrastructure.persistence;

import jakarta.persistence.*;
import lombok.*;

import java.io.Serializable;
import java.time.LocalDateTime;

@Entity
@Table(name = "learning_ai_video_minute_usage")
@IdClass(AiVideoMinuteUsageJpaEntity.Key.class)
@Getter @Setter @Builder @NoArgsConstructor @AllArgsConstructor
class AiVideoMinuteUsageJpaEntity {
    @Id @Column(nullable = false) private String userId;
    @Id @Column(nullable = false) private String periodKey;
    @Column(nullable = false) private long usedMinutes;
    @Column(nullable = false) private long reservedMinutes;
    @Column(nullable = false) private LocalDateTime updatedAt;

    public record Key(String userId, String periodKey) implements Serializable {
    }
}
