package com.cinx.learning.catalog.domain;

/** Where an imported PowerPoint template stands: read by the render worker, reviewed by the instructor, usable. */
public enum BrandTemplateStatus {
    READING,
    NEEDS_REVIEW,
    READY,
    FAILED
}
