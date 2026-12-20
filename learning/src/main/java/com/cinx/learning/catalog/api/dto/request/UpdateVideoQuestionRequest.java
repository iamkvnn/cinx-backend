package com.cinx.learning.catalog.api.dto.request;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import java.util.List;

public record UpdateVideoQuestionRequest(
        @NotBlank
        @Size(max = 2000)
        @Schema(example = "Updated question text?", maxLength = 2000)
        String questionText,
        @Min(0)
        @Schema(example = "150")
        Integer timestampSeconds,
        @Valid
        List<UpdateVideoOptionRequest> options
) {
}
