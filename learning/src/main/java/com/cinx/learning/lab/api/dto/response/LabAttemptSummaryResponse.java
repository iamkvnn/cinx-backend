package com.cinx.learning.lab.api.dto.response;

import com.cinx.learning.lab.domain.LabAttemptPurpose;
import com.cinx.learning.lab.domain.LabAttemptStatus;

import java.math.BigDecimal;
import java.time.LocalDateTime;

public record LabAttemptSummaryResponse(
        String id,
        LabAttemptPurpose purpose,
        String runtimeId,
        LabAttemptStatus status,
        BigDecimal score,
        Boolean passed,
        int passedCases,
        int totalCases,
        LocalDateTime createdAt) implements LabAttemptSummaryPayload {
}
