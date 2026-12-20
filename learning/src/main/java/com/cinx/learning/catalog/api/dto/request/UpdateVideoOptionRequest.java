package com.cinx.learning.catalog.api.dto.request;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record UpdateVideoOptionRequest(
        @Schema(example = "opt_123")
        String id,
        @NotBlank
        @Size(max = 2000)
        @Schema(example = "Updated option text", maxLength = 2000)
        String optionText,
        @Schema(example = "false")
        Boolean isCorrect
) {
}
