package com.cinx.learning.lab.application.query;

import com.cinx.learning.lab.domain.LabComparator;
import com.cinx.learning.lab.domain.LabFileRole;
import com.cinx.learning.lab.domain.LabKind;
import com.cinx.learning.lab.domain.LabMachineProfile;
import com.cinx.learning.lab.domain.LabMode;
import com.cinx.learning.lab.domain.LabRecipe;
import com.cinx.learning.lab.domain.LabSignature;

import java.util.List;

/**
 * What the runner needs of a release ({@code LabBundle} in the internal OpenAPI): tests with their expected values, limits
 * and the signature; a PROJECT's fixed files, editable paths and test ids. Never the statement, hints or model solutions.
 */
public record LabRunnerBundle(
        String releaseId,
        String lessonId,
        String contentHash,
        LabMode mode,
        LabSignature signature,
        LabComparator comparator,
        double floatTolerance,
        int timeLimitMs,
        int memoryLimitMb,
        String sqlSetup,
        List<Language> languages,
        List<TestCase> cases,
        LabKind kind,
        String stackId,
        List<ProjectFile> files,
        List<String> editablePaths,
        List<String> testIds,
        Environment environment,
        List<Step> steps) {

    public LabRunnerBundle {
        steps = steps == null ? null : List.copyOf(steps);
    }

    public LabRunnerBundle(String releaseId, String lessonId, String contentHash, LabMode mode, LabSignature signature,
                           LabComparator comparator, double floatTolerance, int timeLimitMs, int memoryLimitMb, String sqlSetup,
                           List<Language> languages, List<TestCase> cases, LabKind kind, String stackId, List<ProjectFile> files,
                           List<String> editablePaths, List<String> testIds) {
        this(releaseId, lessonId, contentHash, mode, signature, comparator, floatTolerance, timeLimitMs, memoryLimitMb, sqlSetup,
                languages, cases, kind, stackId, files, editablePaths, testIds, null, null);
    }

    public LabRunnerBundle(String releaseId, String lessonId, String contentHash, LabMode mode, LabSignature signature,
                           LabComparator comparator, double floatTolerance, int timeLimitMs, int memoryLimitMb, String sqlSetup,
                           List<Language> languages, List<TestCase> cases) {
        this(releaseId, lessonId, contentHash, mode, signature, comparator, floatTolerance, timeLimitMs, memoryLimitMb, sqlSetup,
                languages, cases, LabKind.CODE, null, List.of(), List.of(), null, null, null);
    }

    /** The machine an ENVIRONMENT release builds (the web never gets this); {@code recipeHash} is null for an empty recipe */
    /** {@code previewPort} is the first of {@code previewPorts}, for a runner from before phase E */
    public record Environment(String imageId, LabMachineProfile profile, LabRecipe recipe, String recipeHash, String setupScript, String workDir,
                              Integer previewPort, List<Integer> previewPorts) {
    }

    /** A task's two scripts, in order */
    public record Step(String id, String checkScript, String solveScript) {
    }

    /** A PROJECT's fixed file (never EDITABLE); tests keep their content here and nothing else of the solution travels */
    public record ProjectFile(String path, LabFileRole role, String content) {
    }

    public record Language(String runtimeId, String starterCode, String solutionCode) {
    }

    /** {@code expected} is null on a check's EXPECTED run */
    public record TestCase(String id, String input, String expected, boolean visible, int weight) {
    }
}
