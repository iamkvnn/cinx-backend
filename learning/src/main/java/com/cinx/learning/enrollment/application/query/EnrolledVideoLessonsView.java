package com.cinx.learning.enrollment.application.query;

import java.util.List;

/** The video lessons of the courses a learner holds, grouped by course; the campus offers them for a club lecture. */
public record EnrolledVideoLessonsView(List<Course> courses) {
    public record Course(String courseId, String title, List<Lesson> lessons) {
    }

    public record Lesson(String lessonId, String title, long durationSec) {
    }
}
