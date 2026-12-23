package com.cinx.learning.catalog.domain;

import com.cinx.learning.shared.domain.AuditedModel;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import lombok.experimental.SuperBuilder;

import java.time.LocalDateTime;

/** One export of an AI lesson draft: a snapshot of what was asked, the files the render worker made, and the minutes it held. */
@Getter
@Setter
@SuperBuilder
@NoArgsConstructor
@AllArgsConstructor
public class AiLessonBuild extends AuditedModel {
    private String courseId;
    /** The lesson's stable id. */
    private String lessonId;
    private AiBuildKind kind;
    private AiBuildStatus status;
    private int percent;
    private String draftId;
    private int draftVersion;
    private String chatTurnId;
    /** The author asked for the finished video to go onto its lesson by itself. */
    private boolean attachWhenReady;
    private String voice;
    private String language;
    private int estimatedSeconds;
    private Integer durationSeconds;
    private long heldMinutes;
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
    /** The course's lesson style as JSON when the build started; null for builds made before styles existed. */
    private String styleSnapshot;
    /** The version of the stored style the snapshot came from; 0 for the default that was never stored. */
    private Integer styleVersion;

    /** Waiting for or inside the worker: the one state that blocks another build of the lesson. */
    public boolean isActive() {
        return status == AiBuildStatus.QUEUED || status == AiBuildStatus.RUNNING;
    }

    /** The object keys this build owns, for the purge. */
    public java.util.List<String> objectKeys() {
        return java.util.stream.Stream.of(pdfKey, videoKey, subtitlesKey, pptxKey)
                .filter(key -> key != null && !key.isBlank()).toList();
    }
}
