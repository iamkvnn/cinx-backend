package com.cinx.learning.catalog.infrastructure.messaging.event;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/** render.brand-template.import.failed v1; code is MACROS, ENCRYPTED, INVALID_FILE, NO_MASTER, TOO_LARGE or READ_FAILED. */
@JsonIgnoreProperties(ignoreUnknown = true)
public record BrandTemplateImportFailedEvent(String templateId, String code, String message) {
}
