package com.cinx.learning.catalog.application.command;

import com.fasterxml.jackson.databind.JsonNode;

/** source is COZX, TEMPLATE or DEFAULT; spec is the style (not needed for DEFAULT); templateId only for TEMPLATE. */
public record SaveLessonStyleCommand(String source, JsonNode spec, String templateId) {
}
