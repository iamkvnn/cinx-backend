package com.cinx.learning.catalog.api.dto.response;

import com.fasterxml.jackson.databind.JsonNode;

import java.time.LocalDateTime;

/** status is READING, NEEDS_REVIEW, READY or FAILED; the JSON members are null until the worker answers. */
public record BrandTemplateResponse(String id, String name, String status, String failureCode, Double aspect, JsonNode layouts,
                                    JsonNode mapping, JsonNode theme, JsonNode replacedFonts, JsonNode warnings,
                                    LocalDateTime createdAt) {
}
