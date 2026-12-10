package com.cinx.learning.catalog.application;

import java.time.ZoneOffset;
import com.cinx.learning.catalog.application.event.CourseRecommendationEvent;
import com.cinx.learning.catalog.application.event.CourseRecommendationPayload;
import com.cinx.learning.catalog.application.mapper.CourseMapper;
import com.cinx.learning.catalog.application.query.CourseView;
import com.cinx.learning.catalog.application.query.UserView;
import com.cinx.learning.catalog.domain.Category;
import com.cinx.learning.catalog.domain.CategoryRepository;
import com.cinx.learning.catalog.domain.Course;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;

/** Builds and enqueues what recommendation is told about a course. */
@Component
@RequiredArgsConstructor
public class CourseRecommendationPublisher {
    private final CourseEvents courseEventProducer;
    private final ICurriculumService curriculumService;
    private final CourseMapper courseMapper;
    private final CategoryRepository categoryRepository;
    private final InstructorDirectory userService;

    public void publish(Course course, CourseView response, String routingKey, String eventType, boolean includeCurriculum) {
        CourseRecommendationPayload payload = new CourseRecommendationPayload(
                response.id(),
                response.title(),
                response.description(),
                response.category(),
                response.instructor() == null ? null : response.instructor().withoutBio(),
                response.images(),
                response.price(),
                response.discountedPrice(),
                response.discountRate(),
                response.rating(),
                response.enrollmentCount(),
                response.isInSubscription(),
                course.getAccessModel() == null ? null : course.getAccessModel().name(),
                course.getSubscriptionFeatureKey(),
                response.duration(),
                response.hasCertificate(),
                response.certificateTitle(),
                response.status(),
                response.publishStatus(),
                includeCurriculum ? curriculumService.getEnrolledCurriculum(course.getId()).sections() : null,
                response.createdAt(),
                response.updatedAt()
        );
        courseEventProducer.publishCourseRecommendationEvent(
                routingKey,
                eventType,
                new CourseRecommendationEvent(payload, LocalDateTime.now(ZoneOffset.UTC))
        );
    }

    /** A counter changed: the event carries no instructor, and recommendation keeps the one it already stores. */
    public void publishCounterChange(Course course) {
        Category category = course.getCategoryId() == null ? null : categoryRepository.findById(course.getCategoryId()).orElse(null);
        publish(course, courseMapper.toResponse(course, category, null), "course.course.updated", "CourseUpdated", false);
    }

    /** The views of these courses, in their order; instructors and categories are each read in one call. */
    public List<CourseView> viewsOf(List<Course> courses) {
        if (courses.isEmpty()) {
            return List.of();
        }
        Map<String, UserView> instructors = userService.getInstructorsByIds(courses.stream().map(Course::getInstructorId).toList())
                .data().stream().collect(Collectors.toMap(UserView::userId, Function.identity(), (a, b) -> a));
        Map<String, Category> categories = categoryRepository
                .findAllById(courses.stream().map(Course::getCategoryId).filter(Objects::nonNull).distinct().toList())
                .stream().collect(Collectors.toMap(Category::getId, Function.identity()));
        return courses.stream()
                .map(course -> courseMapper.toResponse(course, categories.get(course.getCategoryId()), instructors.get(course.getInstructorId())))
                .toList();
    }
}
