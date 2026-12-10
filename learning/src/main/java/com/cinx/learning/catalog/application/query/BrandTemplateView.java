package com.cinx.learning.catalog.application.query;

import com.fasterxml.jackson.databind.JsonNode;

import java.time.LocalDateTime;

/** A template of the brand kit with what was read from it; the JSON members are null until the worker answers. */
public record BrandTemplateView(String id, String name, String status, String failureCode, Double aspect, JsonNode layouts,
                                JsonNode mapping, JsonNode theme, JsonNode replacedFonts, JsonNode warnings, LocalDateTime createdAt) {
}
