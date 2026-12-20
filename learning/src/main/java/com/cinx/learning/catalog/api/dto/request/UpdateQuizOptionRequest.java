package com.cinx.learning.catalog.api.dto.request;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public record UpdateQuizOptionRequest(
        @Schema(example = "opt_123")
        String id,
        @NotBlank
        @Size(max = 2000)
        @Schema(example = "Updated option text", maxLength = 2000)
        String optionText,
        @NotNull
        @Schema(example = "true")
        Boolean isCorrect,
        @Schema(example = "2")
        Integer optionOrder,
        @Size(max = 2000)
        @Schema(example = "Updated Match Text", maxLength = 2000)
        String matchText
) {}

