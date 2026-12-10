package com.cinx.learning.lab.application.query;

import com.cinx.learning.lab.domain.LabCheck;
import com.cinx.learning.lab.domain.LabCheckStatus;

import java.time.LocalDateTime;
import java.util.List;

/** A check of one draft content; {@code contentHash} tells whether it is the current draft's. */
public record LabCheckView(
        String id,
        String contentHash,
        LabCheckStatus status,
        List<LabCheck.Issue> issues,
        List<LabCheck.Language> languages,
        LocalDateTime startedAt,
        LocalDateTime finishedAt) {
}
