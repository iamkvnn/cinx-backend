package com.cinx.learning.reminder.domain;

import java.time.LocalDate;
import java.util.Collection;
import java.util.Map;
import java.util.Set;

/** Port: the reminders already sent. */
public interface StudyReminderLogRepository {
    boolean existsByUserIdAndReminderDate(String userId, LocalDate reminderDate);

    /** Reminders a learner got between two days, both included. */
    long countByUserIdAndReminderDateBetween(String userId, LocalDate from, LocalDate to);

    /** Of these learners, the ones who already got a reminder on this day. */
    Set<String> userIdsRemindedOn(Collection<String> userIds, LocalDate reminderDate);

    /** Reminders per learner between two days, both included, for the learners that got any. */
    Map<String, Long> countsByUserIdBetween(Collection<String> userIds, LocalDate from, LocalDate to);

    /** Written at once, so a second reminder for the same learner and day fails here, inside the caller's transaction. */
    void insert(StudyReminderLog log);
}
