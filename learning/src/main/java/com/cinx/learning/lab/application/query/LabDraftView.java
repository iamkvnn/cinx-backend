package com.cinx.learning.lab.application.query;

import com.cinx.learning.lab.domain.LabComparator;
import com.cinx.learning.lab.domain.LabGradingMode;
import com.cinx.learning.lab.domain.LabKind;
import com.cinx.learning.lab.domain.LabMode;
import com.cinx.learning.lab.domain.LabSignature;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

/** The instructor's draft, hidden cases included; never given to a learner. */
public record LabDraftView(
        String lessonId,
        LabKind kind,
        LabGradingMode grading,
        LabMode mode,
        LabSignature signature,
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

    public record Language(String runtimeId, String starterCode, boolean starterEdited, String solutionCode) {
    }

    public record TestCase(String id, String name, String input, String expected, boolean visible, int weight, boolean expectedLocked) {
    }
}
