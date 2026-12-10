package com.cinx.learning.catalog.api.dto.request;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;

/** The layout index each scene kind uses. */
public record SaveTemplateMappingRequest(@NotNull @Valid Mapping mapping) {
    public record Mapping(@NotNull @Min(0) Integer title, @NotNull @Min(0) Integer bullets, @NotNull @Min(0) Integer code,
                          @NotNull @Min(0) Integer compare, @NotNull @Min(0) Integer takeaway) {
    }
}
