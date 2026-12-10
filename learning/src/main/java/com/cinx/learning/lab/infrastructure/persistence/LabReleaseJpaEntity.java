package com.cinx.learning.lab.infrastructure.persistence;

import com.cinx.common.model.BaseEntity;
import com.cinx.learning.lab.domain.LabCheck;
import com.cinx.learning.lab.domain.LabReleaseStatus;
import com.cinx.learning.lab.domain.LabReviewStatus;
import jakarta.persistence.Column;
import jakarta.persistence.Convert;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Lob;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import lombok.experimental.SuperBuilder;

import java.time.LocalDateTime;

@Entity(name = "LabRelease")
@Table(name = "lab_release")
@Getter
@Setter
@SuperBuilder
@NoArgsConstructor
@AllArgsConstructor
class LabReleaseJpaEntity extends BaseEntity {
    @Column(nullable = false)
    private String lessonId;

    @Column(nullable = false)
    private int number;

    @Column(nullable = false, length = 64)
    private String contentHash;

    @Lob
    @Column(nullable = false, columnDefinition = "JSON")
    private String bundle;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private LabReleaseStatus status;

    @Convert(converter = LabCheckConverter.class)
    @Column(columnDefinition = "JSON")
    private LabCheck validation;

    @Column(nullable = false)
    private String createdBy;

    @Column(nullable = false)
    private LocalDateTime createdAt;

    private LocalDateTime publishedAt;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private LabReviewStatus reviewStatus;

    @Column(length = 1000)
    private String reviewReason;

    private String reviewedBy;

    private LocalDateTime reviewedAt;

    private String reviewSubmittedBy;

    private LocalDateTime reviewSubmittedAt;
}
