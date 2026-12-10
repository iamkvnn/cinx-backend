package com.cinx.learning.lab.domain;

import com.cinx.common.paging.PageQuery;
import com.cinx.common.paging.PageResult;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

/** Port for the stored lab releases. */
public interface LabReleaseRepository {
    Optional<LabRelease> findById(String id);

    /** Locks the row for the rest of the transaction: check results arrive concurrently */
    Optional<LabRelease> findByIdForUpdate(String id);

    /** Newest first */
    List<LabRelease> findByLessonIdAndStatusIn(String lessonId, Collection<LabReleaseStatus> statuses);

    /** The newest release of the lesson made from exactly this content */
    Optional<LabRelease> findLatestByContentHash(String lessonId, String contentHash);

    Optional<LabRelease> findLatest(String lessonId);

    Optional<LabRelease> findPublished(String lessonId);

    /** The newest release of the lesson that has a check, which may not be the newest release (a test machine's snapshot has none) */
    default Optional<LabRelease> findLatestChecked(String lessonId) {
        return findByLessonIdAndStatusIn(lessonId, List.of(LabReleaseStatus.values())).stream().filter(r -> r.getValidation() != null).findFirst();
    }

    /** The lesson's releases an admin has been asked to review or has decided, newest first */
    List<LabRelease> findByLessonIdAndReviewStatusIn(String lessonId, Collection<LabReviewStatus> statuses);

    /** Releases in one review status; PENDING_REVIEW oldest submission first, the rest newest first */
    PageResult<LabRelease> findByReviewStatus(LabReviewStatus status, PageQuery page);

    LabRelease save(LabRelease release);

    void deleteByLessonIds(Collection<String> lessonIds);
}
