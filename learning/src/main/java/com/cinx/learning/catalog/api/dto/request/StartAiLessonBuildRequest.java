package com.cinx.learning.catalog.api.dto.request;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

public record StartAiLessonBuildRequest(
        @Schema(example = "VIDEO", allowableValues = {"READING_PDF", "VIDEO", "SLIDES"})
        @NotBlank @Pattern(regexp = "READING_PDF|VIDEO|SLIDES") String kind,
        @Schema(description = "The assistant's lesson draft to export")
        @NotBlank @Size(max = 64) String draftId,
        @Schema(description = "A voice id for a VIDEO; defaults to the draft's voice")
        @Size(max = 100) String voice,
        @Pattern(regexp = "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}") String chatTurnId,
        @Schema(description = "Attach the finished VIDEO to its lesson, replacing what the lesson holds")
        boolean attachWhenReady
) {
}
