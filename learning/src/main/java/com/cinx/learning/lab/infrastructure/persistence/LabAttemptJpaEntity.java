package com.cinx.learning.lab.infrastructure.persistence;

import com.cinx.common.model.BaseEntity;
import com.cinx.learning.lab.domain.LabAttemptPurpose;
import com.cinx.learning.lab.domain.LabAttemptStatus;
import com.cinx.learning.lab.domain.LabRunResult;
import jakarta.persistence.Column;
import jakarta.persistence.Convert;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import lombok.experimental.SuperBuilder;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Map;

@Entity(name = "LabAttempt")
@Table(name = "lab_attempt")
@Getter
@Setter
@SuperBuilder
@NoArgsConstructor
@AllArgsConstructor
class LabAttemptJpaEntity extends BaseEntity {
    @Column(nullable = false)
    private String lessonId;

    @Column(nullable = false)
    private String releaseId;

    @Column(nullable = false)
    private String userId;

    @Column(nullable = false, length = 40)
    private String runtimeId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private LabAttemptPurpose purpose;

    @Column(nullable = false, columnDefinition = "MEDIUMTEXT")
    private String source;

    @Column(columnDefinition = "MEDIUMTEXT")
    private String customInput;

    @Convert(converter = LabFilesConverter.class)
    @Column(columnDefinition = "JSON")
    private Map<String, String> files;

    private String sessionId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private LabAttemptStatus status;

    @Column(precision = 4, scale = 2)
    private BigDecimal score;

    private Boolean passed;

    @Convert(converter = LabRunResultConverter.class)
    @Column(columnDefinition = "JSON")
    private LabRunResult result;

    private String idempotencyKey;

    @Column(nullable = false)
    private LocalDateTime createdAt;

    private LocalDateTime finishedAt;
}
