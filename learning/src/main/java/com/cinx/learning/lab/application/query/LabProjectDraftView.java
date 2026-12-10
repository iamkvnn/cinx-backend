package com.cinx.learning.lab.application.query;

import com.cinx.learning.lab.domain.LabFileRole;
import com.cinx.learning.lab.domain.LabKind;

import java.math.BigDecimal;
import java.util.List;

/** The instructor's PROJECT draft, solutions and hidden tests included; never given to a learner. */
public record LabProjectDraftView(
        LabKind kind,
        String stackId,
        String statement,
        int estimatedMinutes,
        BigDecimal passScore,
        Integer maxSubmissions,
        int timeLimitSec,
        int memoryLimitMb,
        List<String> hints,
        List<File> files,
        String draftHash,
        boolean tutorEnabled) {

    /** {@code starter} is set for an EDITABLE file only */
    public record File(String path, LabFileRole role, String solution, String starter, boolean starterEdited) {
    }
}
