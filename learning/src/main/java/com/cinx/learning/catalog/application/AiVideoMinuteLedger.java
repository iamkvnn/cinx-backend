package com.cinx.learning.catalog.application;

import java.time.LocalDateTime;

/** The AI video minutes each user has used and holds in one period; the storage port of {@link AiVideoMinuteService}. */
public interface AiVideoMinuteLedger {
    /** Holds minutes for a build while used + held + minutes stays within the limit; false when it would not. */
    boolean reserve(String userId, String periodKey, String buildId, long minutes, long limit, LocalDateTime now);

    /**
     * Charges a held build the minutes it used, never more than it held, and frees its hold; null charges what was held.
     * A build with no open hold is left as it is.
     */
    void settle(String buildId, Long chargedMinutes, LocalDateTime now);

    /** Frees a held build's minutes uncharged; a build with no open hold is left as it is. */
    void release(String buildId, LocalDateTime now);

    /** Minutes already used plus minutes held in the period. */
    long committed(String userId, String periodKey);
}
