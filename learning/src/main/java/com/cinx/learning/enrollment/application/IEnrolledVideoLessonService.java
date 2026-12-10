package com.cinx.learning.enrollment.application;

import com.cinx.learning.enrollment.application.query.EnrolledVideoLessonsView;

/** The video lessons the campus offers for a lecture: a club owner's enrolled courses, a zone host's taught courses. */
public interface IEnrolledVideoLessonService {
    EnrolledVideoLessonsView videoLessonsOf(String userId);

    EnrolledVideoLessonsView taughtVideoLessonsOf(String instructorId);
}
