package com.cinx.learning.catalog.api.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;

/** purpose is LOGO or TEMPLATE. */
public record CreateBrandKitUploadRequest(@NotBlank String purpose, @NotBlank String contentType, @NotNull @Positive Long sizeBytes) {
}
