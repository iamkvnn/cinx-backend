package com.cinx.learning.enrollment.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.cinx.learning.catalog.application.CatalogLookup;
import com.cinx.learning.catalog.application.query.CourseInfo;
import com.cinx.learning.catalog.application.query.LessonInfo;
import com.cinx.learning.catalog.application.query.VideoLessonInfo;
import com.cinx.learning.enrollment.application.query.EnrolledVideoLessonsView;
import com.cinx.learning.enrollment.domain.CourseEntitlement;
import com.cinx.learning.enrollment.domain.CourseEntitlementRepository;
import com.cinx.learning.shared.domain.LessonType;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class EnrolledVideoLessonServiceTest {
    @Mock
    private CourseEntitlementRepository entitlementRepository;
    @Mock
    private CatalogLookup catalogLookup;
    @InjectMocks
    private EnrolledVideoLessonService service;

    @Test
    void groupsVideoLessonsWithAVideoByEntitledCourse() {
        when(entitlementRepository.findAllByUserIdOrderByGrantedAtDesc("u-1")).thenReturn(List.of(
                CourseEntitlement.builder().courseId("c-2").build(),
                CourseEntitlement.builder().courseId("c-1").build()));
        when(catalogLookup.courses(List.of("c-2", "c-1"))).thenReturn(List.of(
                CourseInfo.builder().id("c-1").title("Java").build(),
                CourseInfo.builder().id("c-2").title("SQL").build()));
        when(catalogLookup.readableLessons("c-1")).thenReturn(List.of(
                lesson("l-1", "Intro", LessonType.VIDEO, 90L),
                lesson("l-2", "Reading", LessonType.ARTICLE, null)));
        when(catalogLookup.readableLessons("c-2")).thenReturn(List.of(lesson("l-3", "Joins", LessonType.VIDEO, null)));
        when(catalogLookup.videoLessons(any())).thenReturn(List.of(
                VideoLessonInfo.builder().lessonId("l-1").videoUrl("https://cdn/l-1.mp4").duration(120).build(),
                VideoLessonInfo.builder().lessonId("l-3").videoUrl(null).build()));

        EnrolledVideoLessonsView view = service.videoLessonsOf("u-1");

        assertThat(view.courses()).containsExactly(new EnrolledVideoLessonsView.Course("c-1", "Java",
                List.of(new EnrolledVideoLessonsView.Lesson("l-1", "Intro", 120L))));
    }

    @Test
    void aLearnerWithoutCoursesGetsAnEmptyList() {
        when(entitlementRepository.findAllByUserIdOrderByGrantedAtDesc("u-1")).thenReturn(List.of());

        assertThat(service.videoLessonsOf("u-1").courses()).isEmpty();
        verifyNoInteractions(catalogLookup);
    }

    private static LessonInfo lesson(String id, String title, LessonType type, Long duration) {
        // a lesson row's id differs from its stable id, which video rows and lesson links use
        return LessonInfo.builder().id("row-" + id).stableId(id).title(title).lessonType(type).duration(duration).build();
    }
}
