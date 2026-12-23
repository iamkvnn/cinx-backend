package com.cinx.learning.catalog.api.dto.response;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.time.LocalDateTime;

public record AiLessonBuildResponse(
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
    /** Public links; a file that does not exist is left out. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Files(String pdfUrl, String videoUrl, String subtitlesUrl, String pptxUrl) {
    }
}
