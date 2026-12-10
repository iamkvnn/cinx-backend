package com.cinx.learning.catalog.application;

import com.cinx.learning.catalog.application.command.AiBuildCompletedCommand;
import com.cinx.learning.catalog.application.command.AttachAiLessonBuildCommand;
import com.cinx.learning.catalog.application.command.StartAiLessonBuildCommand;
import com.cinx.learning.catalog.application.query.AiLessonBuildView;
import com.cinx.learning.catalog.application.query.AiLessonBuildsView;

public interface IAiLessonBuildService {
    AiLessonBuildsView list(String currentUserId, String courseId, String lessonId);

    AiLessonBuildView start(String currentUserId, String courseId, String lessonId, StartAiLessonBuildCommand command);

    AiLessonBuildView cancel(String currentUserId, String courseId, String lessonId, String buildId);

    AiLessonBuildView attach(String currentUserId, String courseId, String lessonId, String buildId, AttachAiLessonBuildCommand command);

    /** The worker's progress; ignored once the build ended. */
    void markProgress(String buildId, Integer percent);

    void markCompleted(AiBuildCompletedCommand command);

    void markFailed(String buildId, String code, String message, Integer renderedSeconds);

    /** Deletes unattached builds that ended more than 30 days ago, with their files; returns how many went. */
    int purgeExpired();

    /** Builds the worker stopped reporting on: failed, and their minutes released, so no hold waits for the purge. */
    int sweepStuck();
}
