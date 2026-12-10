package com.cinx.learning.catalog.application.command;

/** A template the instructor uploaded: its display name and the key of the uploaded .pptx or .potx. */
public record ImportBrandTemplateCommand(String name, String sourceKey) {
}
