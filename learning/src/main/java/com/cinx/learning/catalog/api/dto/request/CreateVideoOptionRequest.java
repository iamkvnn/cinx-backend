package com.cinx.learning.catalog.api.dto.request;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public record CreateVideoOptionRequest(
        @NotBlank
        @Size(max = 2000)
        @Schema(example = "Auto-configuration", maxLength = 2000)
        String optionText,
        @NotNull
        @Schema(example = "true")
        Boolean isCorrect
) {
}

