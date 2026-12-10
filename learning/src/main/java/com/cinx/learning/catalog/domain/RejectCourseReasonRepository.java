package com.cinx.learning.catalog.domain;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

/** Port: where RejectCourseReason rows are stored. */
public interface RejectCourseReasonRepository {
    Optional<RejectCourseReason> findByCourse(String courseId);

    List<RejectCourseReason> findByCourses(Collection<String> courseIds);

    void deleteForCourse(String courseId);

    RejectCourseReason save(RejectCourseReason entity);
}
