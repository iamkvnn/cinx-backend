package com.cinx.learning.catalog.domain;

import java.util.Optional;

/** Port: where the lesson style of a course is stored, one row per course. */
public interface CourseLessonStyleRepository {
    Optional<CourseLessonStyle> findByCourseId(String courseId);

    /** Like {@link #findByCourseId} but holds the row until the transaction ends, so two saves cannot take the same version. */
    Optional<CourseLessonStyle> findByCourseIdForUpdate(String courseId);

    /** True when a course's style was made from this template and so still names its images and file. */
    boolean existsByTemplateId(String templateId);

    CourseLessonStyle save(CourseLessonStyle style);
}
