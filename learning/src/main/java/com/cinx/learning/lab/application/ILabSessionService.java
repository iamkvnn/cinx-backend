package com.cinx.learning.lab.application;

import com.cinx.learning.lab.application.query.LabArchiveTicketView;
import com.cinx.learning.lab.application.query.LabSessionTicketView;
import com.cinx.learning.lab.application.query.LabSessionView;
import com.cinx.learning.lab.domain.LabSession;

import java.time.Instant;

/**
 * The machine sessions of ENVIRONMENT labs: start or queue, poll, end, ticket; the runner's updates; the queue's promotion and
 * the reaper. Everything that admits or ends a session holds the session gate, so the cap is never over-admitted.
 */
public interface ILabSessionService {
    /** The learner's live session for the lesson (a second call returns it), or a new one: started now, or QUEUED behind the cap. Another live session of the learner is ended REPLACED. */
    LabSessionView start(String userId, String lessonId);

    /** An instructor's test machine on the current draft: not metered, longer idle limit, and it counts toward the cap */
    LabSessionView startTestMachine(String userId, String courseId, String lessonId);

    /** The owner's session; asking keeps a QUEUED one in the queue */
    LabSessionView get(String userId, String sessionId);

    /** The owner's session after it ended STOPPED; an already finished session is returned as it is */
    LabSessionView end(String userId, String sessionId);

    /** The owner's tickets for a READY session */
    LabSessionTicketView ticket(String userId, String sessionId);

    /** A one-time ticket for the work dir archive of the caller's READY session (BR-LAB-35) */
    LabArchiveTicketView archiveTicket(String userId, String sessionId);

    /** The runner's update; one that does not move the session forward is ignored. Returns whether it was applied. */
    boolean onUpdated(String sessionId, LabSession.Status status, LabSession.Stage stage, LabSession.EndReason endReason, String detail,
                      Instant startedAt, Instant expiresAt);

    /** Ends sessions the runner lost or never answered, drops queued learners who left, and fills free slots; returns how many sessions it touched */
    int tick();
}
