package com.cinx.learning.catalog.application.query;

import java.time.LocalDateTime;

/** One build as its author sees it; the file links appear only once the files exist. */
public record AiLessonBuildView(
        String id,
        String kind,
        String status,
        int percent,
        String draftId,
        String chatTurnId,
        boolean attachWhenReady,
        String voice,
        int draftVersion,
        int estimatedSeconds,
        Integer durationSeconds,
        long heldMinutes,
        Long chargedMinutes,
        Files files,
        String error,
        LocalDateTime createdAt,
        LocalDateTime finishedAt
) {
    public record Files(String pdfUrl, String videoUrl, String subtitlesUrl, String pptxUrl) {
    }
}
