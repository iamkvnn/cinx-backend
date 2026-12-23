package com.cinx.learning.catalog.infrastructure.persistence;

import com.cinx.common.model.AuditableEntity;
import com.cinx.learning.catalog.domain.AiBuildKind;
import com.cinx.learning.catalog.domain.AiBuildStatus;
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

@Entity(name = "AiLessonBuild")
@Table(name = "ai_lesson_build")
@Getter
@Setter
@SuperBuilder
@NoArgsConstructor
@AllArgsConstructor
class AiLessonBuildJpaEntity extends AuditableEntity {
    @Column(nullable = false) private String courseId;
    @Column(nullable = false) private String lessonId;
    @Enumerated(EnumType.STRING) @Column(nullable = false) private AiBuildKind kind;
    @Enumerated(EnumType.STRING) @Column(nullable = false) private AiBuildStatus status;
    @Column(nullable = false) private int percent;
    @Column(nullable = false) private String draftId;
    @Column(nullable = false) private int draftVersion;
    private String chatTurnId;
    @Column(nullable = false) private boolean attachWhenReady;
    private String voice;
    @Column(nullable = false) private String language;
    @Column(nullable = false) private int estimatedSeconds;
    private Integer durationSeconds;
    @Column(nullable = false) private long heldMinutes;
    private Long chargedMinutes;
    private String pdfKey;
    private Long pdfBytes;
    private String videoKey;
    private Long videoBytes;
    private String subtitlesKey;
    private Long subtitlesBytes;
    private String pptxKey;
    private Long pptxBytes;
    private String rendererVersion;
    private String error;
    private LocalDateTime finishedAt;
    private LocalDateTime attachedAt;
    private String attachedLessonId;
    @Column(columnDefinition = "JSON") private String styleSnapshot;
    private Integer styleVersion;
}
