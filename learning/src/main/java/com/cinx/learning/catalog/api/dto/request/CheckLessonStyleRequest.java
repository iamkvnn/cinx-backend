package com.cinx.learning.catalog.api.dto.request;

import com.fasterxml.jackson.databind.JsonNode;
import jakarta.validation.constraints.NotNull;

public record CheckLessonStyleRequest(@NotNull JsonNode spec) {
}
