package com.cinx.learning.lab.api.dto.response;

import com.cinx.learning.lab.domain.LabFileRole;
import com.cinx.learning.lab.domain.LabKind;
import io.swagger.v3.oas.annotations.media.Schema;

import java.math.BigDecimal;
import java.util.List;

/** The instructor's PROJECT draft (the web's {@code LabProjectDraft}), solutions and hidden tests included; {@code draftHash} changes with every content change. */
public record LabProjectDraftResponse(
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
    @Schema(name = "LabDraftFile")
    public record File(String path, LabFileRole role, String solution, String starter, boolean starterEdited) {
    }
}
