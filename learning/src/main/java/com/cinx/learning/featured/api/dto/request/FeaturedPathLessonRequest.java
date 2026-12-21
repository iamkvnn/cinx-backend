package com.cinx.learning.featured.api.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;

public record FeaturedPathLessonRequest(
        @NotBlank String courseId,
        @NotBlank String lessonId,
        @NotNull @PositiveOrZero Integer orderIndex,
        @Size(max = 120) String phase
) {
}
