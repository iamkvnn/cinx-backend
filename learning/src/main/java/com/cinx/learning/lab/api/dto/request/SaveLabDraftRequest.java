package com.cinx.learning.lab.api.dto.request;

import io.swagger.v3.oas.annotations.media.Schema;

import com.cinx.learning.lab.domain.LabComparator;
import com.cinx.learning.lab.domain.LabFileRole;
import com.cinx.learning.lab.domain.LabKind;
import com.cinx.learning.lab.domain.LabMachineProfile;
import com.cinx.learning.lab.domain.LabMode;

import java.math.BigDecimal;
import java.util.List;

/**
 * The whole draft (the web's {@code LabDraft} without {@code contentHash} and {@code updatedAt}). A FUNCTION lab's comparator
 * is always VALUE; a starter is regenerated unless {@code starterEdited}; {@code expected} is read only when {@code expectedLocked}.
 * A PROJECT draft ({@code kind: PROJECT}) is the web's {@code LabProjectDraft}: {@code stackId}, {@code files},
 * {@code timeLimitSec} and the shared fields; the CODE-only fields are ignored. An ENVIRONMENT draft
 * ({@code kind: ENVIRONMENT}) is the web's {@code LabEnvironmentDraft}: {@code imageId}, {@code setupScript}, {@code sessionMinutes},
 * {@code previewPorts}, {@code workDir}, {@code steps}, {@code profile}, {@code recipe} and the shared fields. {@code tutorEnabled}
 * (any kind; null keeps it) switches CozX for learners at once, outside the content hash.
 */
public record SaveLabDraftRequest(
        LabMode mode,
        LabSignatureRequest signature,
        String statement,
        Integer estimatedMinutes,
        BigDecimal passScore,
        Integer timeLimitMs,
        Integer memoryLimitMb,
        LabComparator comparator,
        Integer maxSubmissions,
        String referenceRuntimeId,
        List<Language> languages,
        List<TestCase> cases,
        List<String> hints,
        LabKind kind,
        String stackId,
        Integer timeLimitSec,
        List<File> files,
        String imageId,
        String setupScript,
        Integer sessionMinutes,
        List<PreviewPort> previewPorts,
        String workDir,
        List<Step> steps,
        LabMachineProfile profile,
        LabRecipeRequest recipe,
        Boolean tutorEnabled) {

    public SaveLabDraftRequest(LabMode mode, LabSignatureRequest signature, String statement, Integer estimatedMinutes, BigDecimal passScore,
                               Integer timeLimitMs, Integer memoryLimitMb, LabComparator comparator, Integer maxSubmissions,
                               String referenceRuntimeId, List<Language> languages, List<TestCase> cases,
                               List<String> hints, LabKind kind, String stackId, Integer timeLimitSec,
                               List<File> files) {
        this(mode, signature, statement, estimatedMinutes, passScore, timeLimitMs, memoryLimitMb, comparator, maxSubmissions,
                referenceRuntimeId, languages, cases, hints, kind, stackId, timeLimitSec, files,
                null, null, null, null, null, null, null, null, null);
    }

    public SaveLabDraftRequest(LabMode mode, LabSignatureRequest signature, String statement, Integer estimatedMinutes, BigDecimal passScore,
                               Integer timeLimitMs, Integer memoryLimitMb, LabComparator comparator, Integer maxSubmissions,
                               String referenceRuntimeId, List<Language> languages, List<TestCase> cases,
                               List<String> hints) {
        this(mode, signature, statement, estimatedMinutes, passScore, timeLimitMs, memoryLimitMb, comparator, maxSubmissions,
                referenceRuntimeId, languages, cases, hints, null, null, null, null);
    }

    /** An ENVIRONMENT preview port: the tab's label and the machine's port */
    @Schema(name = "LabDraftPreviewPortRequest")
    public record PreviewPort(Integer port, String label) {
    }

    /** An ENVIRONMENT task; a blank {@code id} gets one */
    @Schema(name = "LabDraftStepRequest")
    public record Step(String id, String title, String body, String checkScript, String solveScript, List<String> hints) {
    }

    /** A PROJECT file; {@code role} null takes the stack catalog's role for the path */
    @Schema(name = "LabDraftFileRequest")
    public record File(String path, LabFileRole role, String solution, String starter, boolean starterEdited) {
    }

    @Schema(name = "LabDraftLanguageRequest")
    public record Language(String runtimeId, String starterCode, boolean starterEdited, String solutionCode) {
    }

    @Schema(name = "LabDraftTestCaseRequest")
    public record TestCase(String id, String name, String input, String expected, boolean visible, Integer weight, boolean expectedLocked) {
    }
}
