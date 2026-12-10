package com.cinx.learning.lab.domain;

import com.cinx.learning.shared.domain.Model;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import lombok.experimental.SuperBuilder;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Map;

/** One run of code against a release. The result keeps every case, hidden ones included; redaction is the reader's job. */
@Getter
@Setter
@SuperBuilder
@NoArgsConstructor
@AllArgsConstructor
public class LabAttempt extends Model {
    private String lessonId;
    private String releaseId;
    private String userId;
    private String runtimeId;
    private LabAttemptPurpose purpose;
    private String source;
    private String customInput;
    /** PROJECT only: the files the attempt supplies, path to content; null for CODE */
    private Map<String, String> files;
    /** ENVIRONMENT submit only: the live session whose machine was graded */
    private String sessionId;
    private LabAttemptStatus status;
    /** 0–10, two decimals; set when a graded attempt is DONE */
    private BigDecimal score;
    private Boolean passed;
    /** The runner's result, every case included; null until the attempt ends */
    private LabRunResult result;
    private String idempotencyKey;
    private LocalDateTime createdAt;
    private LocalDateTime finishedAt;
}
