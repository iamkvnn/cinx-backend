package com.cinx.learning.lab.api.dto.response;

import io.swagger.v3.oas.annotations.media.Schema;

import com.cinx.learning.lab.domain.LabComparator;
import com.cinx.learning.lab.domain.LabFileRole;
import com.cinx.learning.lab.domain.LabKind;
import com.cinx.learning.lab.domain.LabMachineProfile;
import com.cinx.learning.lab.domain.LabMode;
import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.List;

/** {@code LabBundle} of the internal OpenAPI: a release as the runner reads it. {@code testIds} is null on a PROJECT check's own runs and for CODE. */
public record LabBundleResponse(
        String releaseId,
        String lessonId,
        String contentHash,
        @JsonInclude(JsonInclude.Include.NON_NULL) LabMode mode,
        @JsonInclude(JsonInclude.Include.NON_NULL) LabSignatureResponse signature,
        @JsonInclude(JsonInclude.Include.NON_NULL) LabComparator comparator,
        double floatTolerance,
        int timeLimitMs,
        int memoryLimitMb,
        @JsonInclude(JsonInclude.Include.NON_NULL) String sqlSetup,
        List<Language> languages,
        List<TestCase> cases,
        LabKind kind,
        @JsonInclude(JsonInclude.Include.NON_NULL) String stackId,
        List<ProjectFile> files,
        List<String> editablePaths,
        List<String> testIds,
        @JsonInclude(JsonInclude.Include.NON_NULL) Environment environment,
        @JsonInclude(JsonInclude.Include.NON_NULL) List<Step> steps) {

    /**
     * An ENVIRONMENT's machine: {@code profile} STANDARD (the {@code recipe}, no root at runtime) or ROOT ({@code setupScript} runs once
     * as root); {@code recipeHash} is the image cache key, null for an empty recipe; {@code previewPorts} are the lab's preview ports in order and {@code previewPort} the first, null without a preview.
     */
    @Schema(name = "LabBundleEnvironment")
    public record Environment(String imageId, LabMachineProfile profile, LabRecipeResponse recipe, String recipeHash, String setupScript,
                              String workDir, Integer previewPort, List<Integer> previewPorts) {
    }

    /** An ENVIRONMENT task's scripts, in order; they travel only to the runner */
    @Schema(name = "LabBundleStep")
    public record Step(String id, String checkScript, String solveScript) {
    }

    /** A PROJECT's fixed file; the solution of an editable file is never here */
    @Schema(name = "LabBundleProjectFile")
    public record ProjectFile(String path, LabFileRole role, String content) {
    }

    @Schema(name = "LabBundleLanguage")
    public record Language(String runtimeId, String starterCode, String solutionCode) {
    }

    @Schema(name = "LabBundleTestCase")
    public record TestCase(String id, String input, String expected, boolean visible, int weight) {
    }
}
