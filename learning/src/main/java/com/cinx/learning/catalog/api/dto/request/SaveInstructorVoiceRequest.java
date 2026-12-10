package com.cinx.learning.catalog.api.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

public record SaveInstructorVoiceRequest(@NotBlank String fileKey, @NotNull Double durationSeconds) {
}
