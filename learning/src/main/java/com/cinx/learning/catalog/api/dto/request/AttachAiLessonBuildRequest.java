package com.cinx.learning.catalog.api.dto.request;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Size;

public record AttachAiLessonBuildRequest(
        @Schema(description = "The lesson that receives the file; defaults to the lesson the build belongs to")
        @Size(max = 255) String targetLessonId,
        @Schema(description = "Replace a file the lesson already has; without it the call answers 409 LESSON_HAS_FILE")
        Boolean replace
) {
}
