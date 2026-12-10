package com.cinx.learning.lab.api.dto.response;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;

/** {@code GET /api/v1/courses/lab-stacks}: a stack of the catalog with the tree a new lab starts from (the web's {@code LabStack}). */
public record LabStackResponse(
        String id,
        String label,
        String testFramework,
        List<String> libraries,
        String preview,
        int timeLimitSec,
        int memoryLimitMb,
        List<LabProjectDraftResponse.File> template) {
}
