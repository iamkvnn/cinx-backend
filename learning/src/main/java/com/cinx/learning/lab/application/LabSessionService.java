package com.cinx.learning.lab.application;

import java.time.ZoneOffset;
import com.cinx.common.exception.BadRequestException;
import com.cinx.common.exception.NotFoundException;
import com.cinx.learning.catalog.application.ILessonService;
import com.cinx.learning.lab.application.event.LabSessionRequested;
import com.cinx.learning.lab.application.query.LabBundle;
import com.cinx.learning.lab.application.query.LabArchiveTicketView;
import com.cinx.learning.lab.application.query.LabSessionTicketView;
import com.cinx.learning.lab.application.query.LabSessionView;
import com.cinx.learning.lab.domain.LabKind;
import com.cinx.learning.lab.domain.LabLesson;
import com.cinx.learning.lab.domain.LabLessonRepository;
import com.cinx.learning.lab.domain.LabMachineProfile;
import com.cinx.learning.lab.domain.LabPreviewPort;
import com.cinx.learning.lab.domain.LabRelease;
import com.cinx.learning.lab.domain.LabReleaseRepository;
import com.cinx.learning.lab.domain.LabSession;
import com.cinx.learning.lab.domain.LabSessionGate;
import com.cinx.learning.lab.domain.LabSessionRepository;
import com.cinx.learning.shared.domain.LessonType;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.time.LocalDateTime;
import java.util.OptionalInt;

/**
 * Machine sessions. The session gate (one locked row) is taken first by everything that admits, queues or ends a session, so
 * the cap on STARTING + READY machines is never over-admitted however many requests arrive at once; a session row is locked
 * only after the gate. A learner has one live session; a QUEUED one waits its turn by {@code queued_at}.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class LabSessionService implements ILabSessionService {
    static final long SOCKET_TICKET_SECONDS = 60;
    /** The runner removes an expired machine itself; learning steps in only after this grace */
    static final long EXPIRY_GRACE_MINUTES = 2;
    static final long STARTING_TIMEOUT_MINUTES = 10;
    static final int TICK_BATCH = 50;
    /** "Sắp hết giờ" warnings, in minutes left: the first, and the last (BR-LAB-35) */
    static final int FIRST_WARNING = 10;
    static final int LAST_WARNING = 2;

    private final ILessonService lessonService;
    private final LabLessonRepository labs;
    private final LabReleaseRepository releases;
    private final LabSessionRepository sessions;
    private final LabSessionGate gate;
    private final LabAttemptService base;
    private final LabEnvironmentSnapshots snapshots;
    private final LabEnvironmentCatalog catalog;
    private final LabMinuteQuota minutes;
    private final LabRootAccess rootAccess;
    private final LabSessionEvents events;
    private final LabSessionProperties properties;
    private final LabSessionTickets tickets;
    private final LabNotificationEvents notifications;
    private final ObjectMapper json;
    private final Clock clock;

    @Override
    @Transactional
    public LabSessionView start(String userId, String lessonId) {
        LabLesson lab = base.access(userId, lessonId);
        ensureEnvironment(lab);
        LabRelease release = base.publishedFor(lab);
        gate.lock();
        LocalDateTime now = LocalDateTime.now(clock);
        LabSession live = sessions.findLiveByUser(userId).orElse(null);
        if (live != null && live.getLessonId().equals(lessonId) && live.getPurpose() == LabSession.Purpose.LEARN) {
            sessions.touch(live.getId(), now);
            return view(live);
        }
        minutes.ensureCanStart(userId);
        if (live != null) {
            finish(live, LabSession.Status.ENDED, LabSession.EndReason.REPLACED, null, now, true);
        }
        return queue(userId, release, LabSession.Purpose.LEARN, catalog.session().idleMinutes(), now);
    }

    @Override
    @Transactional
    public LabSessionView startTestMachine(String userId, String courseId, String lessonId) {
        lessonService.ensureLessonInstructor(userId, courseId, lessonId, LessonType.LAB);
        LabLesson lab = labs.findById(lessonId).orElseThrow(() -> new NotFoundException("No lab for lesson " + lessonId));
        ensureEnvironment(lab);
        if (lab.getMachineProfile() == LabMachineProfile.ROOT) {
            rootAccess.require(userId);
        }
        gate.lock();
        LocalDateTime now = LocalDateTime.now(clock);
        LabRelease release = snapshots.of(lab, userId);
        LabSession live = sessions.findLiveByUser(userId).orElse(null);
        if (live != null && live.getPurpose() == LabSession.Purpose.AUTHOR && live.getReleaseId().equals(release.getId())) {
            sessions.touch(live.getId(), now);
            return view(live);
        }
        minutes.ensureCanStart(userId, LabSession.Purpose.AUTHOR);
        if (live != null) {
            finish(live, LabSession.Status.ENDED, LabSession.EndReason.REPLACED, null, now, true);
        }
        return queue(userId, release, LabSession.Purpose.AUTHOR, catalog.session().authorIdleMinutes(), now);
    }

    @Override
    @Transactional
    public LabSessionView get(String userId, String sessionId) {
        LabSession session = owned(userId, sessionId);
        if (session.getStatus().live()) {
            sessions.touch(session.getId(), LocalDateTime.now(clock));
        }
        return view(session);
    }

    @Override
    @Transactional
    public LabSessionView end(String userId, String sessionId) {
        owned(userId, sessionId);
        gate.lock();
        LabSession session = sessions.findByIdForUpdate(sessionId).orElseThrow(() -> new NotFoundException("Lab session not found"));
        if (session.getStatus().terminal()) {
            return view(session);
        }
        LocalDateTime now = LocalDateTime.now(clock);
        finish(session, LabSession.Status.ENDED, LabSession.EndReason.STOPPED, null, now, true);
        promote(now);
        return view(session);
    }

    @Override
    @Transactional(readOnly = true)
    public LabSessionTicketView ticket(String userId, String sessionId) {
        LabSession session = owned(userId, sessionId);
        if (session.getStatus() != LabSession.Status.READY) {
            throw new BadRequestException("The machine is not ready");
        }
        Instant now = Instant.now(clock);
        Instant socketExpiry = now.plusSeconds(SOCKET_TICKET_SECONDS);
        String socket = tickets.sign(sessionId, userId, LabSessionTickets.SOCKET, socketExpiry);
        Instant until = session.getExpiresAt() != null ? session.getExpiresAt().atZone(clock.getZone()).toInstant()
                : now.plus(Duration.ofMinutes(Math.max(1, session.getMinutesHeld())));
        List<LabSessionTicketView.Preview> previews = previewPorts(session).stream()
                .map(p -> new LabSessionTicketView.Preview(p.port(), p.label(), trim(properties.previewBaseUrl()) + "/preview/" + sessionId + "/"
                        + tickets.sign(sessionId, userId, LabSessionTickets.PREVIEW, until, p.port()) + "/"))
                .toList();
        return new LabSessionTicketView(trim(properties.socketBaseUrl()) + "/lab-sessions/" + sessionId + "/socket?ticket=" + socket,
                previews, previews.isEmpty() ? null : previews.get(0).url(), socketExpiry);
    }

    @Override
    @Transactional(readOnly = true)
    public LabArchiveTicketView archiveTicket(String userId, String sessionId) {
        LabSession session = owned(userId, sessionId);
        if (session.getStatus() != LabSession.Status.READY) {
            throw new BadRequestException("The machine is not ready");
        }
        Instant expiry = Instant.now(clock).plusSeconds(SOCKET_TICKET_SECONDS);
        // the archive goes through the gateway like the socket, over http(s) instead of ws(s)
        String base = trim(properties.socketBaseUrl()).replaceFirst("^ws", "http");
        return new LabArchiveTicketView(base + "/lab-sessions/" + sessionId + "/archive?ticket="
                + tickets.sign(sessionId, userId, LabSessionTickets.ARCHIVE, expiry), expiry);
    }

    @Override
    @Transactional
    public boolean onUpdated(String sessionId, LabSession.Status status, LabSession.Stage stage, LabSession.EndReason endReason,
                             String detail, Instant startedAt, Instant expiresAt) {
        gate.lock();
        LabSession session = sessions.findByIdForUpdate(sessionId).orElse(null);
        if (session == null || !session.accepts(status)) {
            return false;
        }
        LocalDateTime now = LocalDateTime.now(clock);
        switch (status) {
            case STARTING -> {
                session.setStage(stage);
                sessions.save(session);
            }
            case READY -> {
                session.setStatus(LabSession.Status.READY);
                session.setStage(null);
                session.setStartedAt(startedAt == null ? now : local(startedAt));
                session.setExpiresAt(expiresAt == null ? session.getStartedAt().plusMinutes(session.getMinutesHeld()) : local(expiresAt));
                sessions.save(session);
                notifications.readyAfterQueue(session);
            }
            case ENDED, FAILED -> {
                LabSession.EndReason reason = endReason != null ? endReason
                        : status == LabSession.Status.FAILED ? LabSession.EndReason.FAILED : LabSession.EndReason.STOPPED;
                finish(session, status, reason, detail, now, false);
                promote(now);
            }
            default -> {
                return false;
            }
        }
        return true;
    }

    @Override
    @Transactional
    public int tick() {
        gate.lock();
        LocalDateTime now = LocalDateTime.now(clock);
        int touched = 0;
        for (LabSession s : sessions.findReadyExpiredBefore(now.minusMinutes(EXPIRY_GRACE_MINUTES), TICK_BATCH)) {
            log.warn("Lab session {} outlived its expiry; ending it", s.getId());
            finish(s, LabSession.Status.ENDED, LabSession.EndReason.EXPIRED, null, now, true);
            touched++;
        }
        for (LabSession s : sessions.findStartingSince(now.minusMinutes(STARTING_TIMEOUT_MINUTES), TICK_BATCH)) {
            log.warn("Lab session {} did not start in {} minutes; failing it", s.getId(), STARTING_TIMEOUT_MINUTES);
            finish(s, LabSession.Status.FAILED, LabSession.EndReason.FAILED, "The machine did not start in time", now, true);
            touched++;
        }
        for (LabSession s : sessions.findQueuedNotSeenSince(now.minusSeconds(catalog.session().queueLeaveSeconds()), TICK_BATCH)) {
            finish(s, LabSession.Status.ENDED, LabSession.EndReason.IDLE, null, now, false);
            touched++;
        }
        warn(now);
        promote(now);
        return touched;
    }

    /** Each learner's session is told once at 10 and once at 2 minutes left; one that already passed 10 gets only the 2 */
    private void warn(LocalDateTime now) {
        for (LabSession s : sessions.findLearnersToWarn(now.plusMinutes(FIRST_WARNING), LAST_WARNING, TICK_BATCH)) {
            int mark = !s.getExpiresAt().isAfter(now.plusMinutes(LAST_WARNING)) ? LAST_WARNING : FIRST_WARNING;
            if (s.getWarnedMinutes() != null && s.getWarnedMinutes() <= mark) {
                continue;
            }
            s.setWarnedMinutes(mark);
            sessions.save(s);
            notifications.ending(s, mark);
        }
    }

    /** The owner's session as a view, with the queue position of a QUEUED one */
    LabSessionView view(LabSession session) {
        return LabSessionViews.of(session, session.getStatus() == LabSession.Status.QUEUED ? (int) sessions.queuePosition(session) : null);
    }

    private LabSessionView queue(String userId, LabRelease release, LabSession.Purpose purpose, int idleMinutes, LocalDateTime now) {
        LabBundle bundle = bundleOf(release);
        LabSession created = sessions.save(LabSession.builder()
                .lessonId(release.getLessonId())
                .releaseId(release.getId())
                .userId(userId)
                .purpose(purpose)
                .status(LabSession.Status.QUEUED)
                .minutesHeld(lengthOf(bundle))
                .idleMinutes(idleMinutes)
                .createdAt(now)
                .queuedAt(now)
                .lastSeenAt(now)
                .build());
        promote(now);
        return view(sessions.findById(created.getId()).orElse(created));
    }

    /** Starts queued sessions, longest waiting first, while a slot is free; a queued session that cannot start leaves the queue. */
    private void promote(LocalDateTime now) {
        long free = properties.maxSessions() - sessions.countRunning();
        while (free > 0) {
            var batch = sessions.findQueued((int) free);
            if (batch.isEmpty()) {
                return;
            }
            for (LabSession queued : batch) {
                if (begin(queued, now)) {
                    free--;
                }
            }
        }
    }

    private boolean begin(LabSession session, LocalDateTime now) {
        if (session.getLastSeenAt().isBefore(now.minusSeconds(catalog.session().queueLeaveSeconds()))) {
            finish(session, LabSession.Status.ENDED, LabSession.EndReason.IDLE, null, now, false);
            return false;
        }
        LabRelease release = releases.findById(session.getReleaseId()).orElse(null);
        if (release == null) {
            finish(session, LabSession.Status.FAILED, LabSession.EndReason.FAILED, "The release is gone", now, false);
            return false;
        }
        int length = lengthOf(bundleOf(release));
        OptionalInt held = minutes.tryHold(session.getUserId(), session.getId(), session.getPurpose(), length);
        if (held.isEmpty()) {
            finish(session, LabSession.Status.FAILED, LabSession.EndReason.FAILED,
                    session.getPurpose() == LabSession.Purpose.AUTHOR ? "No test machine minutes left" : "No machine minutes left", now, false);
            return false;
        }
        length = held.getAsInt();
        session.setStatus(LabSession.Status.STARTING);
        session.setStartingAt(now);
        session.setMinutesHeld(length);
        sessions.save(session);
        events.request(LabSessionRequested.start(session.getId(), session.getLessonId(), release.getId(), release.getContentHash(),
                session.getPurpose().name(), length, session.getIdleMinutes(), Instant.now(clock)));
        return true;
    }

    /** Moves a session to a terminal status and settles its minutes; a machine that may exist gets a STOP. */
    private void finish(LabSession session, LabSession.Status status, LabSession.EndReason reason, String detail, LocalDateTime now,
                        boolean stopMachine) {
        boolean hadMachine = session.getStatus() == LabSession.Status.STARTING || session.getStatus() == LabSession.Status.READY;
        boolean charge = status == LabSession.Status.ENDED && session.getStartedAt() != null;
        session.setStatus(status);
        session.setStage(null);
        session.setEndReason(reason);
        session.setDetail(detail);
        session.setEndedAt(now);
        if (hadMachine) {
            if (charge) {
                session.setMinutesUsed(minutes.settle(session.getId(), Duration.between(session.getStartedAt().atOffset(ZoneOffset.UTC), now.atOffset(ZoneOffset.UTC)).toSeconds(),
                        session.getMinutesHeld()));
            } else {
                minutes.release(session.getId());
                session.setMinutesUsed(0);
            }
        }
        sessions.save(session);
        if (stopMachine && hadMachine) {
            events.request(LabSessionRequested.stop(session.getId(), Instant.now(clock)));
        }
    }

    private LabSession owned(String userId, String sessionId) {
        return sessions.findById(sessionId).filter(s -> s.getUserId().equals(userId))
                .orElseThrow(() -> new NotFoundException("Lab session not found"));
    }

    private List<LabPreviewPort> previewPorts(LabSession session) {
        LabBundle.Environment environment = releases.findById(session.getReleaseId()).map(r -> bundleOf(r).environment()).orElse(null);
        return environment == null ? List.of() : environment.previewPorts();
    }

    private static int lengthOf(LabBundle bundle) {
        return bundle.environment() == null ? 60 : bundle.environment().sessionMinutes();
    }

    private static void ensureEnvironment(LabLesson lab) {
        if (lab.getKind() != LabKind.ENVIRONMENT) {
            throw new BadRequestException("This lab has no machine");
        }
    }

    private LocalDateTime local(Instant instant) {
        return LocalDateTime.ofInstant(instant, clock.getZone());
    }

    private static String trim(String base) {
        return base.endsWith("/") ? base.substring(0, base.length() - 1) : base;
    }

    private LabBundle bundleOf(LabRelease release) {
        try {
            return json.readValue(release.getBundle(), LabBundle.class);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Cannot read the bundle of release " + release.getId(), e);
        }
    }
}
