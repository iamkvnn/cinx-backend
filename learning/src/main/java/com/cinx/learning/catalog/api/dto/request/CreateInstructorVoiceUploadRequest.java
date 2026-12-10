package com.cinx.learning.catalog.api.dto.request;

import jakarta.validation.constraints.NotBlank;

public record CreateInstructorVoiceUploadRequest(@NotBlank String contentType) {
}
