package com.cinx.learning.lab.application;

import com.cinx.learning.lab.application.event.LabSessionRequested;
import com.cinx.learning.lab.domain.LabSession;
import com.cinx.learning.lab.domain.LabSessionGate;
import com.cinx.learning.lab.domain.LabSessionRepository;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/** In-memory stores for the machine-session tests. */
final class LabEnvironmentFakes {
    private LabEnvironmentFakes() {
    }

    /** A clock the test moves forward */
    static class MutableClock extends Clock {
        private Instant now;

        MutableClock(Instant start) {
            this.now = start;
        }

        void advance(Duration by) {
            now = now.plus(by);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }

    /** The lab notifications the services sent, in order */
    static class Notifications implements LabNotifications {
        final List<Object> sent = new java.util.ArrayList<>();

        public void sessionReady(com.cinx.learning.lab.application.event.LabSessionReady event) {
            sent.add(event);
        }

        public void sessionEnding(com.cinx.learning.lab.application.event.LabSessionEnding event) {
            sent.add(event);
        }

        public void reviewDecided(com.cinx.learning.lab.application.event.LabReviewDecided event) {
            sent.add(event);
        }
    }

    static class Sessions implements LabSessionRepository {
        final Map<String, LabSession> rows = new LinkedHashMap<>();

        List<LabSession> withStatus(LabSession.Status status) {
            return rows.values().stream().filter(s -> s.getStatus() == status).toList();
        }

        public Optional<LabSession> findById(String id) {
            return Optional.ofNullable(rows.get(id));
        }

        public Optional<LabSession> findByIdForUpdate(String id) {
            return findById(id);
        }

        public Optional<LabSession> findLiveByUser(String userId) {
            return rows.values().stream().filter(s -> s.getUserId().equals(userId) && s.getStatus().live())
                    .max(Comparator.comparing(LabSession::getCreatedAt));
        }

        public Optional<LabSession> findLatestLearnSession(String userId, String lessonId) {
            return rows.values().stream().filter(s -> s.getUserId().equals(userId) && s.getLessonId().equals(lessonId)
                    && s.getPurpose() == LabSession.Purpose.LEARN).max(Comparator.comparing(LabSession::getCreatedAt));
        }

        public long countRunning() {
            return rows.values().stream().filter(s -> s.getStatus() == LabSession.Status.STARTING || s.getStatus() == LabSession.Status.READY).count();
        }

        public List<LabSession> findQueued(int limit) {
            return withStatus(LabSession.Status.QUEUED).stream()
                    .sorted(Comparator.comparing(LabSession::getQueuedAt).thenComparing(LabSession::getId)).limit(limit).toList();
        }

        public long queuePosition(LabSession session) {
            return withStatus(LabSession.Status.QUEUED).stream()
                    .filter(s -> s.getQueuedAt().isBefore(session.getQueuedAt())
                            || (s.getQueuedAt().isEqual(session.getQueuedAt()) && s.getId().compareTo(session.getId()) < 0)).count() + 1;
        }

        public List<LabSession> findReadyExpiredBefore(LocalDateTime instant, int limit) {
            return withStatus(LabSession.Status.READY).stream().filter(s -> s.getExpiresAt() != null && s.getExpiresAt().isBefore(instant)).limit(limit).toList();
        }

        public List<LabSession> findLearnersToWarn(LocalDateTime endingBefore, int lastWarning, int limit) {
            return withStatus(LabSession.Status.READY).stream()
                    .filter(s -> s.getPurpose() == LabSession.Purpose.LEARN && s.getExpiresAt() != null && !s.getExpiresAt().isAfter(endingBefore))
                    .filter(s -> s.getWarnedMinutes() == null || s.getWarnedMinutes() > lastWarning)
                    .sorted(java.util.Comparator.comparing(LabSession::getExpiresAt)).limit(limit).toList();
        }

        public List<LabSession> findStartingSince(LocalDateTime instant, int limit) {
            return withStatus(LabSession.Status.STARTING).stream().filter(s -> s.getStartingAt().isBefore(instant)).limit(limit).toList();
        }

        public List<LabSession> findQueuedNotSeenSince(LocalDateTime instant, int limit) {
            return withStatus(LabSession.Status.QUEUED).stream().filter(s -> s.getLastSeenAt().isBefore(instant)).limit(limit).toList();
        }

        public void touch(String id, LocalDateTime now) {
            LabSession s = rows.get(id);
            if (s != null && s.getStatus().live()) {
                s.setLastSeenAt(now);
            }
        }

        public LabSession save(LabSession session) {
            if (session.getId() == null) {
                session.setId(UUID.randomUUID().toString());
            }
            rows.put(session.getId(), session);
            return session;
        }
    }

    static class Gate implements LabSessionGate {
        int locks;

        public void lock() {
            locks++;
        }
    }

    static class MinuteLedger implements LabMinuteLedger {
        final Map<String, String> holds = new HashMap<>();
        final Map<String, Long> held = new HashMap<>();
        final Map<String, Long> charged = new HashMap<>();
        final Map<String, String> periods = new HashMap<>();
        long used;

        long reserved() {
            return holds.entrySet().stream().filter(e -> e.getValue().equals("RESERVED")).mapToLong(e -> held.get(e.getKey())).sum();
        }

        public boolean reserve(String userId, String periodKey, String sessionId, long minutes, long limit, LocalDateTime now) {
            if (used + reserved() + minutes > limit) {
                return false;
            }
            holds.put(sessionId, "RESERVED");
            periods.put(sessionId, periodKey);
            held.put(sessionId, minutes);
            return true;
        }

        public void settle(String sessionId, long chargedMinutes, LocalDateTime now) {
            if ("RESERVED".equals(holds.get(sessionId))) {
                holds.put(sessionId, "SETTLED");
                charged.put(sessionId, chargedMinutes);
                used += chargedMinutes;
            }
        }

        public void release(String sessionId, LocalDateTime now) {
            if ("RESERVED".equals(holds.get(sessionId))) {
                holds.put(sessionId, "RELEASED");
            }
        }

        public long spent(String userId, String periodKey) {
            return used + reserved();
        }
    }

    /** Records what the services ask the runner */
    static class Events implements LabSessionEvents {
        final List<LabSessionRequested> sent = new ArrayList<>();

        public void request(LabSessionRequested request) {
            sent.add(request);
        }

        List<LabSessionRequested> starts() {
            return sent.stream().filter(r -> r.action().equals("START")).toList();
        }

        List<LabSessionRequested> stops() {
            return sent.stream().filter(r -> r.action().equals("STOP")).toList();
        }
    }
}
