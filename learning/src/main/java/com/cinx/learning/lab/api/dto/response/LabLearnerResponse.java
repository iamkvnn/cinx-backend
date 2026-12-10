package com.cinx.learning.lab.api.dto.response;

import io.swagger.v3.oas.annotations.media.Schema;

import com.cinx.learning.lab.domain.LabComparator;
import com.cinx.learning.lab.domain.LabMode;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

/** The released lab for a learner (the web's {@code LabView}); hidden tests appear only as {@code hiddenCaseCount}. */
public record LabLearnerResponse(
        String lessonId,
        String releaseId,
        String statement,
        LabMode mode,
        LabSignatureResponse signature,
        int estimatedMinutes,
        BigDecimal passScore,
        int timeLimitMs,
        int memoryLimitMb,
        LabComparator comparator,
        List<Language> languages,
        List<VisibleCase> visibleCases,
        int hiddenCaseCount,
        List<String> hints,
        Integer maxSubmissions,
        long submissionsUsed,
        BigDecimal bestScore,
        boolean passed,
        Map<String, String> workspace,
        String lastRuntimeId,
        Long runsLeftThisMonth,
        boolean tutorEnabled) implements LabLearnerPayload {

    @Schema(name = "LabLearnerLanguage")
    public record Language(String runtimeId, String label, String fileName, String starterCode) {
    }

    @Schema(name = "LabVisibleCase")
    public record VisibleCase(String id, String name, String input, String expected) {
    }
}
