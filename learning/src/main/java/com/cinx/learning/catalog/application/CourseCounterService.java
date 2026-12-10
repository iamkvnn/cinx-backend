package com.cinx.learning.catalog.application;

import com.cinx.common.paging.PageQuery;
import com.cinx.common.paging.PageResult;
import com.cinx.learning.catalog.application.query.CourseView;
import com.cinx.learning.catalog.domain.Course;
import com.cinx.learning.catalog.domain.CourseRepository;
import com.cinx.learning.shared.domain.CourseStatus;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

/**
 * Rating and enrollment counters of a course. Each change publishes the recommendation event from the row alone, so
 * the outbox row commits with the write and no call to the user service is made while the transaction is open.
 */
@Service
@RequiredArgsConstructor
public class CourseCounterService implements ICourseCounterService {
    private static final int REPLAY_PAGE_SIZE = 100;
    private static final String REPLAY_ORDER = "{\"createdAt\":\"ASC\",\"id\":\"ASC\"}";

    private final CourseRepository courseRepository;
    private final CourseRecommendationPublisher recommendations;

    @Override
    @Transactional
    public void updateCourseRating(String courseId, Double rating) {
        Course course = course(courseId);
        course.setRating(rating);
        recommendations.publishCounterChange(courseRepository.save(course));
    }

    @Override
    @Transactional
    public void updateCourseRatingStats(String courseId, Double rating, long ratingCount) {
        Course course = course(courseId);
        course.setRating(rating);
        course.setRatingCount(ratingCount);
        recommendations.publishCounterChange(courseRepository.save(course));
    }

    @Override
    @Transactional
    public void increaseEnrollmentCount(String courseId) {
        Course course = course(courseId);
        course.setEnrollmentCount(course.getEnrollmentCount() == null ? 1L : course.getEnrollmentCount() + 1);
        recommendations.publishCounterChange(courseRepository.save(course));
    }

    /** Pages through the published courses; instructors are read once per page, and each event commits on its own. */
    @Override
    public void replayRecommendationEvents() {
        int page = 1;
        PageResult<Course> batch;
        do {
            batch = courseRepository.searchAll(null, null, null, null, null, null, null, null, CourseStatus.PUBLISHED, null,
                    new PageQuery(page, REPLAY_PAGE_SIZE, REPLAY_ORDER));
            List<Course> courses = batch.content();
            List<CourseView> views = recommendations.viewsOf(courses);
            for (int i = 0; i < courses.size(); i++) {
                recommendations.publish(courses.get(i), views.get(i), "course.course.updated", "CourseUpdated", true);
            }
            page++;
        } while (page <= batch.totalPages());
    }

    private Course course(String courseId) {
        return Courses.require(courseRepository, courseId);
    }
}
