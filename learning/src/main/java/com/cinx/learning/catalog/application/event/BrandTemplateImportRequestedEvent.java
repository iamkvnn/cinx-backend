package com.cinx.learning.catalog.application.event;

/** learning.brand-template.import.requested: the render worker reads a template and writes the images it extracts under outputPrefix. */
public record BrandTemplateImportRequestedEvent(String templateId, String ownerId, String sourceKey, String outputPrefix) {
}
