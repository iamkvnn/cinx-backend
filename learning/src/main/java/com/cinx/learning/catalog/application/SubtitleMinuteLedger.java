package com.cinx.learning.catalog.application;

import java.time.LocalDateTime;

/** The subtitle minutes each user has used and holds in one period; the storage port of {@link SubtitleMinuteService}. */
public interface SubtitleMinuteLedger {
    /** Holds minutes for a job while used + held + minutes stays within the limit; false when it would not. */
    boolean reserve(String userId, String periodKey, String jobId, long minutes, long limit, LocalDateTime now);

    /**
     * Charges a held job the minutes it used and frees its hold; null charges what was held (a worker that does not
     * report the length). A job with no open hold is left as it is.
     */
    void settle(String jobId, Long chargedMinutes, LocalDateTime now);

    /** Frees a held job's minutes uncharged; a job with no open hold is left as it is. */
    void release(String jobId, LocalDateTime now);
}
