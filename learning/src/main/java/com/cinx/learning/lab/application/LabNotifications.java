package com.cinx.learning.lab.application;

import com.cinx.learning.lab.application.event.LabReviewDecided;
import com.cinx.learning.lab.application.event.LabSessionEnding;
import com.cinx.learning.lab.application.event.LabSessionReady;

/**
 * What the notification service is told about labs (BR-LAB-36), through the outbox so each commits with the change that
 * caused it. Each event id is derived from what it is about, so a second publish of the same fact is refused.
 */
public interface LabNotifications {
    void sessionReady(LabSessionReady event);

    void sessionEnding(LabSessionEnding event);

    void reviewDecided(LabReviewDecided event);
}
