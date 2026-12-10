package com.cinx.learning.enrollment.application;

import com.cinx.learning.enrollment.application.query.InstructorCourseView;
import java.util.List;

/** Whether a learner belongs to an instructor's audience; the campus admits such learners to the instructor's zone. */
public interface IInstructorLearnerAccessService {
    boolean holdsCourseOf(String instructorId, String userId);

    /** How many distinct learners hold at least one of the instructor's courses. */
    long learnerCountOf(String instructorId);

    /** The distinct learners holding at least one of the instructor's courses; the campus tells them about new events. */
    List<String> learnerIdsOf(String instructorId);

    /** The published courses the instructor owns or teaches as an active instructor, by title, with whether the user holds each. */
    List<InstructorCourseView> coursesOf(String instructorId, String userId);

    /** The distinct learners entitled to the course, without its owner and instructors; the campus tells them about its events. */
    List<String> learnerIdsOfCourse(String courseId);
}
