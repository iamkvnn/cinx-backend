package com.cinx.learning.catalog.api.dto.request;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public record CreateQuizOptionRequest(
        @NotBlank
        @Size(max = 2000)
        @Schema(example = "Single Responsibility Principle", maxLength = 2000)
        String optionText,
        @NotNull
        @Schema(example = "true")
        Boolean isCorrect,
        @Schema(example = "1")
        Integer optionOrder,
        @Size(max = 2000)
        @Schema(example = "Match Text Example", maxLength = 2000)
        String matchText
) {
}

