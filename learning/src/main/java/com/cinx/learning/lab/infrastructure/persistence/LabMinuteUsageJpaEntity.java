package com.cinx.learning.lab.infrastructure.persistence;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.io.Serializable;
import java.time.LocalDateTime;

@Entity
@Table(name = "learning_lab_minute_usage")
@IdClass(LabMinuteUsageJpaEntity.Key.class)
@Getter @Setter @Builder @NoArgsConstructor @AllArgsConstructor
class LabMinuteUsageJpaEntity {
    @Id @Column(nullable = false) private String userId;
    @Id @Column(nullable = false) private String periodKey;
    @Column(nullable = false) private long usedMinutes;
    @Column(nullable = false) private long reservedMinutes;
    @Column(nullable = false) private LocalDateTime updatedAt;

    public record Key(String userId, String periodKey) implements Serializable {
    }
}
