package com.cinx.learning.catalog.api.dto.request;

import com.cinx.learning.catalog.domain.VideoQuizQuestionType;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;

public record CreateVideoQuestionRequest(
        @NotBlank
        @Size(max = 2000)
        @Schema(example = "What is the primary role of Spring Boot?", maxLength = 2000)
        String questionText,
        @NotNull
        @Schema(example = "SINGLE_CHOICE")
        VideoQuizQuestionType questionType,
        @NotNull
        @Min(0)
        @Schema(example = "120")
        Integer timestampSeconds,
        @NotEmpty
        @Valid
        List<CreateVideoOptionRequest> options
) {
}

