package com.cinx.learning.catalog.application.query;

import com.fasterxml.jackson.databind.JsonNode;

/** The style a build starts with and the stored version it came from (0 for a default that was never stored). */
public record LessonStyleSnapshot(JsonNode spec, int version) {
}
