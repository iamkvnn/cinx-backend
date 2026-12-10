package com.cinx.learning.catalog.domain;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;

/** A PowerPoint template of a brand kit, as the render worker read it; at most three per user. The JSON fields hold the worker's data as sent. */
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class InstructorBrandTemplate {
    private String id;
    private String userId;
    private String name;
    /** The uploaded .pptx or .potx. */
    private String sourceKey;
    private BrandTemplateStatus status;
    private String failureCode;
    /** Slide width over height. */
    private Double aspect;
    private String layoutsJson;
    private String mappingJson;
    private String themeJson;
    private String replacedFontsJson;
    private String warningsJson;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
