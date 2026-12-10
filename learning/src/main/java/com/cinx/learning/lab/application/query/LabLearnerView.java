package com.cinx.learning.lab.application.query;

import com.cinx.learning.lab.domain.LabComparator;
import com.cinx.learning.lab.domain.LabMode;
import com.cinx.learning.lab.domain.LabSignature;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

/** The released lab as a learner sees it (the web's {@code LabView}): hidden tests are only counted (BR-LAB-07). */
public record LabLearnerView(
        String lessonId,
        String releaseId,
        String statement,
        LabMode mode,
        LabSignature signature,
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
        boolean tutorEnabled) {

    public record Language(String runtimeId, String label, String fileName, String starterCode) {
    }

    public record VisibleCase(String id, String name, String input, String expected) {
    }
}
