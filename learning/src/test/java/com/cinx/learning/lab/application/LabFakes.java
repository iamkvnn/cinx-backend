package com.cinx.learning.lab.application;

import com.cinx.learning.lab.domain.LabAttempt;
import com.cinx.learning.lab.domain.LabAttemptPurpose;
import com.cinx.learning.lab.domain.LabAttemptRepository;
import com.cinx.learning.lab.domain.LabAttemptStatus;
import com.cinx.learning.lab.domain.LabLesson;
import com.cinx.learning.lab.domain.LabLessonRepository;
import com.cinx.learning.lab.domain.LabRelease;
import com.cinx.learning.lab.domain.LabReleaseRepository;
import com.cinx.learning.lab.domain.LabReleaseStatus;
import com.cinx.learning.lab.domain.LabWorkspace;
import com.cinx.learning.lab.domain.LabWorkspaceRepository;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/** In-memory stores for the lab services' tests. */
final class LabFakes {
    private LabFakes() {
    }

    static class Labs implements LabLessonRepository {
        final Map<String, LabLesson> rows = new HashMap<>();

        public Optional<LabLesson> findById(String lessonId) {
            return Optional.ofNullable(rows.get(lessonId));
        }

        public List<LabLesson> findAllByIds(Collection<String> lessonIds) {
            return lessonIds.stream().map(rows::get).filter(java.util.Objects::nonNull).toList();
        }

        public LabLesson save(LabLesson lab) {
            rows.put(lab.getLessonId(), lab);
            return lab;
        }

        public void deleteByLessonIds(Collection<String> lessonIds) {
            lessonIds.forEach(rows::remove);
        }
    }

    static class Releases implements LabReleaseRepository {
        final Map<String, LabRelease> rows = new HashMap<>();

        List<LabRelease> all() {
            return rows.values().stream().sorted(Comparator.comparing(LabRelease::getNumber)).toList();
        }

        public Optional<LabRelease> findById(String id) {
            return Optional.ofNullable(rows.get(id));
        }

        public Optional<LabRelease> findByIdForUpdate(String id) {
            return findById(id);
        }

        public List<LabRelease> findByLessonIdAndStatusIn(String lessonId, Collection<LabReleaseStatus> statuses) {
            return all().reversed().stream().filter(r -> r.getLessonId().equals(lessonId) && statuses.contains(r.getStatus())).toList();
        }

        public Optional<LabRelease> findLatestByContentHash(String lessonId, String contentHash) {
            return all().reversed().stream().filter(r -> r.getLessonId().equals(lessonId) && r.getContentHash().equals(contentHash)).findFirst();
        }

        public Optional<LabRelease> findLatest(String lessonId) {
            return all().reversed().stream().filter(r -> r.getLessonId().equals(lessonId)).findFirst();
        }

        public Optional<LabRelease> findPublished(String lessonId) {
            return findByLessonIdAndStatusIn(lessonId, List.of(LabReleaseStatus.PUBLISHED)).stream().findFirst();
        }

        public List<LabRelease> findByLessonIdAndReviewStatusIn(String lessonId, Collection<com.cinx.learning.lab.domain.LabReviewStatus> statuses) {
            return all().reversed().stream().filter(r -> r.getLessonId().equals(lessonId) && statuses.contains(r.getReviewStatus())).toList();
        }

        public com.cinx.common.paging.PageResult<LabRelease> findByReviewStatus(com.cinx.learning.lab.domain.LabReviewStatus status,
                                                                              com.cinx.common.paging.PageQuery page) {
            var matching = all().stream().filter(r -> r.getReviewStatus() == status)
                    .sorted(Comparator.comparing(LabRelease::getReviewSubmittedAt, Comparator.nullsLast(Comparator.naturalOrder()))).toList();
            int from = Math.min(matching.size(), (page.page() - 1) * page.size());
            return new com.cinx.common.paging.PageResult<>(matching.subList(from, Math.min(matching.size(), from + page.size())), page.page(), page.size(), matching.size());
        }

        public LabRelease save(LabRelease release) {
            if (release.getId() == null) {
                release.setId(UUID.randomUUID().toString());
            }
            rows.put(release.getId(), release);
            return release;
        }

        public void deleteByLessonIds(Collection<String> lessonIds) {
        }
    }

    static class Attempts implements LabAttemptRepository {
        final Map<String, LabAttempt> rows = new LinkedHashMap<>();

        private java.util.stream.Stream<LabAttempt> of(String userId, String lessonId) {
            return rows.values().stream().filter(a -> a.getUserId().equals(userId) && a.getLessonId().equals(lessonId));
        }

        public Optional<LabAttempt> findById(String id) {
            return Optional.ofNullable(rows.get(id));
        }

        public Optional<LabAttempt> findByUserIdAndIdempotencyKey(String userId, String idempotencyKey) {
            return rows.values().stream().filter(a -> a.getUserId().equals(userId) && idempotencyKey.equals(a.getIdempotencyKey())).findFirst();
        }

        public List<LabAttempt> findRecent(String userId, String lessonId, Collection<LabAttemptPurpose> purposes, int limit) {
            return of(userId, lessonId).filter(a -> purposes.contains(a.getPurpose()))
                    .sorted(Comparator.comparing(LabAttempt::getCreatedAt).reversed()).limit(limit).toList();
        }

        public List<LabAttempt> findByReleaseId(String releaseId) {
            return rows.values().stream().filter(a -> a.getReleaseId().equals(releaseId)).toList();
        }

        public Map<String, Long> countLearnersByRelease(Collection<String> releaseIds) {
            return Map.of();
        }

        public boolean existsInFlight(String userId, String lessonId) {
            return of(userId, lessonId).anyMatch(a -> a.getStatus() == LabAttemptStatus.QUEUED || a.getStatus() == LabAttemptStatus.RUNNING);
        }

        public long countCreatedSince(String userId, LocalDateTime since) {
            return rows.values().stream().filter(a -> a.getUserId().equals(userId) && !a.getCreatedAt().isBefore(since)).count();
        }

        public long countSubmissions(String userId, String lessonId) {
            return of(userId, lessonId).filter(a -> a.getPurpose() == LabAttemptPurpose.SUBMIT && a.getStatus() != LabAttemptStatus.ERROR).count();
        }

        public Optional<LabAttempt> findBestSubmission(String userId, String lessonId) {
            return of(userId, lessonId).filter(a -> a.getPurpose() == LabAttemptPurpose.SUBMIT && a.getStatus() == LabAttemptStatus.DONE)
                    .max(Comparator.comparing(LabAttempt::getScore));
        }

        boolean stuck;

        public List<LabAttempt> findStuck(Collection<LabAttemptStatus> statuses, LocalDateTime createdBefore, int limit) {
            return !stuck ? List.of() : rows.values().stream()
                    .filter(a -> statuses.contains(a.getStatus()) && a.getCreatedAt().isBefore(createdBefore)).limit(limit).toList();
        }

        public LabAttempt save(LabAttempt attempt) {
            if (attempt.getId() == null) {
                attempt.setId(UUID.randomUUID().toString());
            }
            rows.put(attempt.getId(), attempt);
            return attempt;
        }

        public void deleteByLessonIds(Collection<String> lessonIds) {
        }
    }

    static class Workspaces implements LabWorkspaceRepository {
        final Map<String, LabWorkspace> rows = new LinkedHashMap<>();

        public Optional<LabWorkspace> find(String userId, String lessonId, String runtimeId) {
            return Optional.ofNullable(rows.get(userId + "/" + lessonId + "/" + runtimeId));
        }

        public List<LabWorkspace> findByUserIdAndLessonId(String userId, String lessonId) {
            return rows.values().stream().filter(w -> w.getUserId().equals(userId) && w.getLessonId().equals(lessonId)).toList();
        }

        public LabWorkspace save(LabWorkspace workspace) {
            rows.put(workspace.getUserId() + "/" + workspace.getLessonId() + "/" + workspace.getRuntimeId(), workspace);
            return workspace;
        }

        public void deleteByLessonIds(Collection<String> lessonIds) {
        }
    }

    static class Ledger implements LabRunLedger {
        final Map<String, String> holds = new HashMap<>();
        long spent;

        public boolean reserve(String userId, String periodKey, String attemptId, long limit, LocalDateTime now) {
            if (spent + 1 > limit) {
                return false;
            }
            spent++;
            holds.put(attemptId, "RESERVED");
            return true;
        }

        public void settle(String attemptId, LocalDateTime now) {
            holds.replace(attemptId, "RESERVED", "SETTLED");
        }

        public void release(String attemptId, LocalDateTime now) {
            if (holds.replace(attemptId, "RESERVED", "RELEASED")) {
                spent--;
            }
        }

        public long spent(String userId, String periodKey) {
            return spent;
        }
    }
}
