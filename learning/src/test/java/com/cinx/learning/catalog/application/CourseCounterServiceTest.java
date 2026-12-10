package com.cinx.learning.catalog.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.cinx.common.dto.ApiResponse;
import com.cinx.common.paging.PageQuery;
import com.cinx.common.paging.PageResult;
import com.cinx.learning.catalog.application.event.CourseRecommendationEvent;
import com.cinx.learning.catalog.application.mapper.CourseMapper;
import com.cinx.learning.catalog.application.query.CourseView;
import com.cinx.learning.catalog.domain.CategoryRepository;
import com.cinx.learning.catalog.domain.Course;
import com.cinx.learning.catalog.domain.CourseRepository;
import com.cinx.learning.shared.domain.CourseStatus;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

/** A counter change publishes its recommendation event without asking the user service for the instructor. */
@ExtendWith(MockitoExtension.class)
class CourseCounterServiceTest {
    @Mock CourseRepository courseRepository;
    @Mock CategoryRepository categoryRepository;
    @Mock InstructorDirectory userService;
    @Mock(answer = org.mockito.Answers.RETURNS_DEEP_STUBS) ICurriculumService curriculumService;
    @Mock CourseMapper courseMapper;
    @Mock CourseEvents courseEventProducer;
    @Mock CourseView view;
    CourseCounterService service;

    @org.junit.jupiter.api.BeforeEach
    void setUp() {
        service = new CourseCounterService(courseRepository,
                new CourseRecommendationPublisher(courseEventProducer, curriculumService, courseMapper, categoryRepository, userService));
    }

    private static Course published(String id) {
        Course course = new Course();
        course.setId(id);
        course.setInstructorId("instructor-1");
        course.setStatus(CourseStatus.PUBLISHED);
        return course;
    }

    @Test
    void anEnrollmentCountChangeIsPublishedFromTheRowAlone() {
        Course course = published("c1");
        when(courseRepository.findById("c1")).thenReturn(Optional.of(course));
        when(courseRepository.save(course)).thenReturn(course);
        when(courseMapper.toResponse(eq(course), isNull(), isNull())).thenReturn(view);

        service.increaseEnrollmentCount("c1");

        assertThat(course.getEnrollmentCount()).isEqualTo(1L);
        ArgumentCaptor<CourseRecommendationEvent> event = ArgumentCaptor.forClass(CourseRecommendationEvent.class);
        verify(courseEventProducer).publishCourseRecommendationEvent(eq("course.course.updated"), eq("CourseUpdated"), event.capture());
        assertThat(event.getValue().course().instructor()).isNull();
        verify(userService, never()).getInstructorById(any());
    }

    @Test
    void theReplayReadsInstructorsOncePerPage() {
        Course first = published("c1");
        Course second = published("c2");
        when(courseRepository.searchAll(isNull(), isNull(), isNull(), isNull(), isNull(), isNull(), isNull(), isNull(),
                eq(CourseStatus.PUBLISHED), isNull(), any(PageQuery.class)))
                .thenReturn(new PageResult<>(List.of(first, second), 1, 100, 2));
        when(userService.getInstructorsByIds(anyList())).thenReturn(new ApiResponse<>(true, "ok", List.of()));
        when(categoryRepository.findAllById(any())).thenReturn(List.of());
        when(courseMapper.toResponse(any(Course.class), any(), any())).thenReturn(view);

        service.replayRecommendationEvents();

        verify(userService, times(1)).getInstructorsByIds(anyList());
        verify(userService, never()).getInstructorById(any());
        verify(courseEventProducer, times(2)).publishCourseRecommendationEvent(any(), any(), any());
    }
}
