package com.cinx.learning.instructor.application;

import com.cinx.common.paging.PageResult;
import com.cinx.learning.instructor.application.IInstructorCourseService.LearnerFilter;
import com.cinx.learning.instructor.application.IInstructorCourseService.LearnerSort;
import com.cinx.learning.instructor.application.query.CourseLearnersView;

import java.time.LocalDateTime;
import java.util.List;

/** Port: the per-learner read model of a course, one row per (course, learner), filtered, sorted and paged by the store. */
public interface CourseLearnerRows {
    void joined(String courseId, String userId, LocalDateTime joinedAt);

    void progress(String courseId, String userId, int completedItems, int totalItems, Double avgScore);

    void activity(String courseId, String userId, LocalDateTime at, long addedSeconds);

    void certificate(String courseId, String userId, CourseLearnersView.CertificateState state, String requestId);

    /** Learners who joined, a page of them; {@code foldedNeedle} is matched against the folded name, null for no search. */
    PageResult<Stored> search(String courseId, String foldedNeedle, LearnerFilter filter, LocalDateTime inactiveBefore,
                              LearnerSort sort, boolean ascending, int page, int size);

    Totals totals(String courseId, LocalDateTime inactiveBefore, LocalDateTime joinedAfter);

    /** Learners of the course whose name was never read from the user service. */
    List<String> userIdsWithoutName(String courseId);

    void name(String courseId, String userId, String name, String foldedName, String avatarUrl, LocalDateTime checkedAt);

    /** A row as stored, with when its name was last read from the user service (null: never). */
    record Stored(CourseLearnersView.Row row, LocalDateTime nameCheckedAt) {
    }

    record Totals(long all, long completed, long inactive, long joinedAfter) {
    }
}
