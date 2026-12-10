package com.cinx.learning.catalog.infrastructure.messaging.event;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.JsonNode;

/** render.brand-template.import.completed v1: the layouts, the proposed mapping, the theme, the replaced fonts and the warnings. */
@JsonIgnoreProperties(ignoreUnknown = true)
public record BrandTemplateImportCompletedEvent(String templateId, Double aspect, JsonNode layouts, JsonNode mapping, JsonNode theme,
                                                JsonNode replacedFonts, JsonNode warnings) {
}
