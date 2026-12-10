package com.cinx.learning.lab.domain;

import java.util.List;

/** A stack from {@code contracts/labs/cinx-lab-stacks.yaml}: what a PROJECT lab builds on, and the tree a new lab starts from. */
public record LabStack(
        String id,
        String label,
        String language,
        String testFramework,
        List<String> libraries,
        String preview,
        int timeLimitSec,
        int memoryLimitMb,
        List<String> stackFiles,
        List<TemplateFile> template) {

    public LabStack {
        libraries = libraries == null ? List.of() : List.copyOf(libraries);
        stackFiles = stackFiles == null ? List.of() : List.copyOf(stackFiles);
        template = template == null ? List.of() : List.copyOf(template);
    }

    public record TemplateFile(String path, LabFileRole role, String content) {
    }
}
