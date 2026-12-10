package com.cinx.learning.lab.application;

import java.time.LocalDateTime;

/** The machine minutes each learner has used and holds in one period; the storage port of {@link LabMinuteQuota}. */
public interface LabMinuteLedger {
    /** Holds minutes for a session while used + held + minutes stays within the limit; false when it would not. */
    boolean reserve(String userId, String periodKey, String sessionId, long minutes, long limit, LocalDateTime now);

    /** Charges a held session the minutes it used and frees its hold; a session with no open hold is left as it is. */
    void settle(String sessionId, long chargedMinutes, LocalDateTime now);

    /** Frees a held session's minutes uncharged; a session with no open hold is left as it is. */
    void release(String sessionId, LocalDateTime now);

    /** Minutes used plus minutes held in the period */
    long spent(String userId, String periodKey);
}
