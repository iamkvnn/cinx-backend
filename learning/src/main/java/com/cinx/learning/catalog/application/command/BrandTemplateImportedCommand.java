package com.cinx.learning.catalog.application.command;

import com.fasterxml.jackson.databind.JsonNode;

/** What the render worker read from a template, as it sent it. */
public record BrandTemplateImportedCommand(String templateId, Double aspect, JsonNode layouts, JsonNode mapping, JsonNode theme,
                                           JsonNode replacedFonts, JsonNode warnings) {
}
