package com.cinx.learning.lab.application;

import java.time.LocalDateTime;

/** The lab runs each learner has used and holds in one period; the storage port of {@link LabRunQuota}. */
public interface LabRunLedger {
    /** Holds one run for the attempt while used + held stays within the limit; false when it would not. */
    boolean reserve(String userId, String periodKey, String attemptId, long limit, LocalDateTime now);

    /** Charges a held attempt; an attempt with no open hold is left as it is. */
    void settle(String attemptId, LocalDateTime now);

    /** Frees a held attempt uncharged; an attempt with no open hold is left as it is. */
    void release(String attemptId, LocalDateTime now);

    /** Runs used plus runs held in the period */
    long spent(String userId, String periodKey);
}
