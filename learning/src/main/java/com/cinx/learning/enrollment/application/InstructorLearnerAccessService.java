package com.cinx.learning.enrollment.application;

import com.cinx.learning.catalog.application.CatalogLookup;
import com.cinx.learning.catalog.application.query.CourseInfo;
import com.cinx.learning.enrollment.application.query.InstructorCourseView;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class InstructorLearnerAccessService implements IInstructorLearnerAccessService {
    private final CatalogLookup catalogLookup;
    private final EnrollmentAccess enrollmentAccess;

    /** True when the learner holds an entitlement to at least one course of the instructor. */
    @Override
    @Transactional(readOnly = true)
    public boolean holdsCourseOf(String instructorId, String userId) {
        List<String> courseIds = catalogLookup.courseIdsOfInstructor(instructorId);
        return !courseIds.isEmpty() && !enrollmentAccess.entitledCourseIds(userId, courseIds).isEmpty();
    }

    @Override
    @Transactional(readOnly = true)
    public long learnerCountOf(String instructorId) {
        return catalogLookup.courseIdsOfInstructor(instructorId).stream()
                .flatMap(courseId -> enrollmentAccess.userIdsOfCourse(courseId).stream())
                .distinct().count();
    }

    @Override
    @Transactional(readOnly = true)
    public List<String> learnerIdsOf(String instructorId) {
        return catalogLookup.courseIdsOfInstructor(instructorId).stream()
                .flatMap(courseId -> enrollmentAccess.userIdsOfCourse(courseId).stream())
                .distinct().toList();
    }

    @Override
    @Transactional(readOnly = true)
    public List<InstructorCourseView> coursesOf(String instructorId, String userId) {
        List<String> courseIds = catalogLookup.courseIdsOfInstructor(instructorId).stream().distinct().toList();
        if (courseIds.isEmpty()) {
            return List.of();
        }
        List<CourseInfo> courses = catalogLookup.publishedCourses(courseIds);
        if (courses.isEmpty()) {
            return List.of();
        }
        Set<String> entitled = enrollmentAccess.entitledCourseIds(userId, courses.stream().map(CourseInfo::getId).toList());
        return courses.stream()
                .sorted(Comparator.comparing(CourseInfo::getTitle, Comparator.nullsLast(String.CASE_INSENSITIVE_ORDER)))
                .map(course -> new InstructorCourseView(course.getId(), course.getTitle(), course.thumbnailUrl(),
                        entitled.contains(course.getId())))
                .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public List<String> learnerIdsOfCourse(String courseId) {
        Set<String> team = new HashSet<>(catalogLookup.teamOf(courseId));
        return enrollmentAccess.userIdsOfCourse(courseId).stream()
                .filter(userId -> !team.contains(userId))
                .distinct().toList();
    }
}
