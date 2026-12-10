package com.cinx.learning.lab.application.query;

import java.util.List;

/** A stack of the catalog with the tree a new lab starts from. */
public record LabStackView(
        String id,
        String label,
        String testFramework,
        List<String> libraries,
        String preview,
        int timeLimitSec,
        int memoryLimitMb,
        List<LabProjectDraftView.File> template) {
}
