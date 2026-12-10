package com.cinx.learning.lab.application;

import com.cinx.learning.lab.application.query.LabSessionView;
import com.cinx.learning.lab.domain.LabSession;

/** Maps a session to what its owner reads. */
final class LabSessionViews {
    private LabSessionViews() {
    }

    static LabSessionView of(LabSession s, Integer queuePosition) {
        return new LabSessionView(s.getId(), s.getLessonId(), s.getStatus(), queuePosition, s.getStatus() == LabSession.Status.STARTING ? s.getStage() : null,
                s.getStartedAt(), s.getExpiresAt(), s.getIdleMinutes(), s.getEndedAt(), s.getEndReason(), s.getMinutesHeld(), s.getMinutesUsed());
    }
}
