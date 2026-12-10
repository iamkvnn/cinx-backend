package com.cinx.learning.catalog.domain;

import java.util.Collection;
import java.util.Map;
import java.util.Optional;

/** Port: where CourseDraft rows are stored. */
public interface CourseDraftRepository {
    Optional<CourseDraft> findByCourse(String courseId);

    /** The draft of each of these courses that has one, by course id, in one query. */
    Map<String, CourseDraft> findByCourseIn(Collection<String> courseIds);

    void delete(CourseDraft entity);

    CourseDraft save(CourseDraft entity);
}
