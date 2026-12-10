package com.cinx.learning.catalog.application.command;

/** What the instructor is about to upload: purpose LOGO or TEMPLATE, its media type and size. */
public record CreateBrandKitUploadCommand(String purpose, String contentType, long sizeBytes) {
}
