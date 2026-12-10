package com.cinx.learning.lab.api.dto.response;

import io.swagger.v3.oas.annotations.media.Schema;

import com.cinx.learning.lab.domain.LabComparator;
import com.cinx.learning.lab.domain.LabGradingMode;
import com.cinx.learning.lab.domain.LabKind;
import com.cinx.learning.lab.domain.LabMode;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

/** The instructor's draft, hidden cases included; {@code contentHash} changes with every content change. */
public record LabDraftResponse(
        String lessonId,
        LabKind kind,
        LabGradingMode grading,
        LabMode mode,
        LabSignatureResponse signature,
        String statement,
        int estimatedMinutes,
        BigDecimal passScore,
        int timeLimitMs,
        int memoryLimitMb,
        LabComparator comparator,
        Integer maxSubmissions,
        String referenceRuntimeId,
        List<Language> languages,
        List<TestCase> cases,
        List<String> hints,
        String contentHash,
        LocalDateTime updatedAt,
        boolean tutorEnabled) {

    @Schema(name = "LabDraftLanguage")
    public record Language(String runtimeId, String starterCode, boolean starterEdited, String solutionCode) {
    }

    /** {@code expected} is null until the reference solution fills it */
    @Schema(name = "LabDraftTestCase")
    public record TestCase(String id, String name, String input, String expected, boolean visible, int weight, boolean expectedLocked) {
    }
}
