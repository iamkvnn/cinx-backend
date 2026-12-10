package com.cinx.learning.lab.application.query;

import com.cinx.learning.lab.domain.LabComparator;
import com.cinx.learning.lab.domain.LabFileRole;
import com.cinx.learning.lab.domain.LabKind;
import com.cinx.learning.lab.application.kind.LabKinds;
import com.cinx.learning.lab.domain.LabLesson;
import com.cinx.learning.lab.domain.LabMachineProfile;
import com.cinx.learning.lab.domain.LabPreviewPort;
import com.cinx.learning.lab.domain.LabRecipe;
import com.cinx.learning.lab.domain.LabMode;
import com.cinx.learning.lab.domain.LabSignature;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.math.BigDecimal;
import java.util.List;

/**
 * What a release freezes: everything learners and the runner read, hidden tests included. The stored JSON has no release
 * id or hash; the internal bundle endpoint adds them. A PROJECT's bundle has {@code files} (solutions included) and, once
 * its check passed, {@code tests}: the solution's test list, which scores and redacts every attempt. Fields a later version
 * dropped (such as {@code solutionAfterFails}) are ignored when an older release is read.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record LabBundle(
        LabMode mode,
        LabSignature signature,
        String statement,
        int estimatedMinutes,
        BigDecimal passScore,
        Integer maxSubmissions,
        int timeLimitMs,
        int memoryLimitMb,
        LabComparator comparator,
        double floatTolerance,
        String sqlSetup,
        String referenceRuntimeId,
        List<Language> languages,
        List<TestCase> cases,
        List<String> hints,
        LabKind kind,
        String stackId,
        List<ProjectFile> files,
        List<ProjectTest> tests,
        Environment environment,
        List<Step> steps) {

    @JsonCreator
    public LabBundle {
        kind = kind == null ? LabKind.CODE : kind;
        files = files == null ? List.of() : List.copyOf(files);
        steps = steps == null ? List.of() : List.copyOf(steps);
    }

    public LabBundle(LabMode mode, LabSignature signature, String statement, int estimatedMinutes, BigDecimal passScore,
                     Integer maxSubmissions, int timeLimitMs, int memoryLimitMb, LabComparator comparator,
                     double floatTolerance, String sqlSetup, String referenceRuntimeId, List<Language> languages, List<TestCase> cases,
                     List<String> hints, LabKind kind, String stackId, List<ProjectFile> files, List<ProjectTest> tests) {
        this(mode, signature, statement, estimatedMinutes, passScore, maxSubmissions, timeLimitMs, memoryLimitMb,
                comparator, floatTolerance, sqlSetup, referenceRuntimeId, languages, cases, hints, kind, stackId, files, tests, null, List.of());
    }

    public LabBundle(LabMode mode, LabSignature signature, String statement, int estimatedMinutes, BigDecimal passScore,
                     Integer maxSubmissions, int timeLimitMs, int memoryLimitMb, LabComparator comparator,
                     double floatTolerance, String sqlSetup, String referenceRuntimeId, List<Language> languages, List<TestCase> cases,
                     List<String> hints) {
        this(mode, signature, statement, estimatedMinutes, passScore, maxSubmissions, timeLimitMs, memoryLimitMb,
                comparator, floatTolerance, sqlSetup, referenceRuntimeId, languages, cases, hints, LabKind.CODE, null, List.of(), null);
    }

    public record Language(String runtimeId, String starterCode, String solutionCode) {
    }

    public record TestCase(String id, String name, String input, String expected, boolean visible, int weight) {
    }

    /** {@code content} is the file itself unless EDITABLE, where it is the solution and {@code starter} the learner's start */
    public record ProjectFile(String path, LabFileRole role, String content, String starter) {
    }

    /** A test of the solution's list; {@code hidden} unless its file is a VISIBLE_TEST file */
    public record ProjectTest(String id, String file, String name, boolean hidden) {
    }

    /**
     * ENVIRONMENT: the machine; {@code sessionMinutes} is the length of one session. {@code recipeHash} is the runner's cache
     * key (null for an empty recipe). A bundle stored before the profiles existed has neither: it is ROOT when it has a setup script.
     */
    public record Environment(String imageId, LabMachineProfile profile, LabRecipe recipe, String recipeHash, String setupScript,
                              int sessionMinutes, List<LabPreviewPort> previewPorts, String workDir) {
        public Environment {
            setupScript = setupScript == null ? "" : setupScript;
            profile = profile != null ? profile : setupScript.isBlank() ? LabMachineProfile.STANDARD : LabMachineProfile.ROOT;
            recipe = recipe == null ? LabRecipe.EMPTY : recipe;
            previewPorts = previewPorts == null ? List.of() : List.copyOf(previewPorts);
        }

        public Environment(String imageId, String setupScript, int sessionMinutes, List<LabPreviewPort> previewPorts, String workDir) {
            this(imageId, null, null, null, setupScript, sessionMinutes, previewPorts, workDir);
        }

        /** Reads a stored bundle; one stored before ports had labels has a single {@code previewPort}. */
        @JsonCreator
        static Environment read(@JsonProperty("imageId") String imageId, @JsonProperty("profile") LabMachineProfile profile,
                                @JsonProperty("recipe") LabRecipe recipe, @JsonProperty("recipeHash") String recipeHash,
                                @JsonProperty("setupScript") String setupScript, @JsonProperty("sessionMinutes") int sessionMinutes,
                                @JsonProperty("previewPorts") List<LabPreviewPort> previewPorts,
                                @JsonProperty("previewPort") Integer previewPort, @JsonProperty("workDir") String workDir) {
            List<LabPreviewPort> ports = previewPorts != null ? previewPorts
                    : previewPort == null ? List.of() : List.of(new LabPreviewPort(previewPort, LabPreviewPort.DEFAULT_LABEL));
            return new Environment(imageId, profile, recipe, recipeHash, setupScript, sessionMinutes, ports, workDir);
        }

        /** The first port, which older pages show as their only preview */
        @com.fasterxml.jackson.annotation.JsonIgnore
        public Integer firstPort() {
            return previewPorts.isEmpty() ? null : previewPorts.get(0).port();
        }
    }

    /** ENVIRONMENT: a task with both of its scripts; these never leave learning but for the runner's bundle */
    public record Step(String id, String title, String body, String checkScript, String solveScript, List<String> hints) {
        public Step {
            hints = hints == null ? List.of() : List.copyOf(hints);
        }
    }

    public LabBundle withTests(List<ProjectTest> tests) {
        return new LabBundle(mode, signature, statement, estimatedMinutes, passScore, maxSubmissions, timeLimitMs,
                memoryLimitMb, comparator, floatTolerance, sqlSetup, referenceRuntimeId, languages, cases, hints, kind, stackId, files, tests,
                environment, steps);
    }

    /** The bundle the lab's kind freezes from a draft; a lab with no kind is a CODE lab. */
    public static LabBundle of(LabLesson lab) {
        return LabKinds.of(lab.getKind()).bundle(lab);
    }
}
