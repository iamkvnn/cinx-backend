package com.cinx.learning.catalog.api.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record ImportBrandTemplateRequest(@NotBlank @Size(max = 100) String name, @NotBlank @Size(max = 300) String sourceKey) {
}
