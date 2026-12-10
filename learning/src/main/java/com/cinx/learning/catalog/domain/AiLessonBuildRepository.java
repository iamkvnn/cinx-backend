package com.cinx.learning.catalog.domain;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

/** Port: where AiLessonBuild rows are stored. */
public interface AiLessonBuildRepository {
    Optional<AiLessonBuild> findById(String id);

    Optional<AiLessonBuild> findByIdAndLessonId(String id, String lessonId);

    /** Newest first. */
    List<AiLessonBuild> findByLessonIdOrderByCreatedAtDesc(String lessonId);

    /** The ATTACHED builds of a course, newest first. */
    List<AiLessonBuild> findAttachedByCourseId(String courseId);

    boolean existsByLessonIdAndStatusIn(String lessonId, List<AiBuildStatus> statuses);

    /** Builds in one of these states that finished before the cutoff, at most {@code limit}. */
    List<AiLessonBuild> findFinishedBefore(List<AiBuildStatus> statuses, LocalDateTime cutoff, int limit);

    /** Builds in one of these states not written since the cutoff, at most {@code limit}. */
    List<AiLessonBuild> findIdleSince(List<AiBuildStatus> statuses, LocalDateTime cutoff, int limit);

    /** Writes the build; a new one is flushed at once so the one-active-build key refuses a second one here. */
    AiLessonBuild save(AiLessonBuild build);

    void deleteAll(Iterable<AiLessonBuild> builds);
}
