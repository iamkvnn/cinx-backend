package com.cinx.learning.reminder.application;

import com.cinx.learning.reminder.domain.ReminderReason;

import java.util.Map;

/**
 * One reminder: why, the text, where it opens, and the facts the text was written from.
 */
public record ReminderMessage(ReminderReason reason, String title, String body, String actionUrl, Map<String, Object> facts) {
}
