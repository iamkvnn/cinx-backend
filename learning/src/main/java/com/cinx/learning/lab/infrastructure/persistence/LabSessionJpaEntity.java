package com.cinx.learning.lab.infrastructure.persistence;

import com.cinx.common.model.BaseEntity;
import com.cinx.learning.lab.domain.LabSession;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import lombok.experimental.SuperBuilder;

import java.time.LocalDateTime;

@Entity(name = "LabSession")
@Table(name = "lab_session")
@Getter
@Setter
@SuperBuilder
@NoArgsConstructor
@AllArgsConstructor
class LabSessionJpaEntity extends BaseEntity {
    @Column(nullable = false)
    private String lessonId;

    @Column(nullable = false)
    private String releaseId;

    @Column(nullable = false)
    private String userId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 10)
    private LabSession.Purpose purpose;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 10)
    private LabSession.Status status;

    @Enumerated(EnumType.STRING)
    @Column(length = 10)
    private LabSession.Stage stage;

    @Enumerated(EnumType.STRING)
    @Column(length = 10)
    private LabSession.EndReason endReason;

    @Column(length = 2048)
    private String detail;

    @Column(nullable = false)
    private int minutesHeld;

    private Integer minutesUsed;

    @Column(nullable = false)
    private int idleMinutes;

    @Column(nullable = false)
    private LocalDateTime createdAt;

    @Column(nullable = false)
    private LocalDateTime queuedAt;

    @Column(nullable = false)
    private LocalDateTime lastSeenAt;

    private LocalDateTime startingAt;
    private LocalDateTime startedAt;
    private LocalDateTime expiresAt;
    private LocalDateTime endedAt;

    private Integer warnedMinutes;
}
