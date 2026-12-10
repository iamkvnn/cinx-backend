package com.cinx.learning.lab.application.command;

import com.cinx.learning.lab.domain.LabComparator;
import com.cinx.learning.lab.domain.LabMode;
import com.cinx.learning.lab.domain.LabSignature;

import java.math.BigDecimal;
import java.util.List;

/** The whole draft as the Studio holds it; a save replaces the stored draft. */
public record SaveLabDraftCommand(
        LabMode mode,
        LabSignature signature,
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
        List<String> hints) {

    public SaveLabDraftCommand {
        languages = languages == null ? List.of() : languages;
        cases = cases == null ? List.of() : cases;
        hints = hints == null ? List.of() : hints;
    }

    public record Language(String runtimeId, String starterCode, boolean starterEdited, String solutionCode) {
    }

    /** {@code id} is kept only when it names a case of this lab already; {@code expected} is kept only when locked. */
    public record TestCase(String id, String name, String input, String expected, boolean visible, Integer weight, boolean expectedLocked) {
    }
}
