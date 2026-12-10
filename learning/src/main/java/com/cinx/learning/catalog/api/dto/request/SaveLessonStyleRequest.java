package com.cinx.learning.catalog.api.dto.request;

import com.fasterxml.jackson.databind.JsonNode;
import jakarta.validation.constraints.NotBlank;

/** source is COZX, TEMPLATE or DEFAULT; spec is a LessonStyle (contracts/lesson-style), checked by the service. */
public record SaveLessonStyleRequest(@NotBlank String source, JsonNode spec, String templateId) {
}
