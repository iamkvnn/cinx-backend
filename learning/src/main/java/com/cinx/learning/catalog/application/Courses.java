package com.cinx.learning.catalog.application;

import com.cinx.common.exception.NotFoundException;
import com.cinx.learning.catalog.domain.Course;
import com.cinx.learning.catalog.domain.CourseRepository;

/** The one place that says "course not found", so every lookup answers with the same message. */
final class Courses {

    private Courses() {
    }

    static Course require(CourseRepository courses, String courseId) {
        return courses.findById(courseId).orElseThrow(() -> notFound(courseId));
    }

    static NotFoundException notFound(String courseId) {
        return new NotFoundException("Course not found with id: " + courseId);
    }
}
