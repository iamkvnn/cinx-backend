package com.cinx.learning.learningpath.application;

import com.cinx.learning.catalog.application.CatalogLookup;
import com.cinx.learning.catalog.application.ICourseService;
import com.cinx.learning.catalog.application.query.CourseImageView;
import com.cinx.learning.catalog.application.query.CourseView;
import com.cinx.learning.catalog.application.query.LessonInfo;
import com.cinx.learning.catalog.application.query.VideoLessonInfo;
import com.cinx.learning.lab.application.LabLookup;
import com.cinx.learning.learningpath.application.query.LearningPathItemView;
import com.cinx.learning.learningpath.application.query.LearningPathView;
import com.cinx.learning.shared.domain.LessonType;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class LearningPathItemEnricherTest {
    private final CatalogLookup catalog = mock(CatalogLookup.class);
    private final ICourseService courses = mock(ICourseService.class);
    private final LabLookup labs = mock(LabLookup.class);
    private final LearningPathItemEnricher enricher = new LearningPathItemEnricher(catalog, courses, labs);

    @Test
    @Tag("TC-PATH-06-02")
    void eachItemCarriesItsCourseLessonMinutesAndEntitlement() {
        CourseView javaCourse = mock(CourseView.class);
        when(javaCourse.id()).thenReturn("c1");
        when(javaCourse.title()).thenReturn("Java nhập môn");
        when(javaCourse.images()).thenReturn(List.of(new CourseImageView("i1", "https://cdn.example/c1.jpg")));
        CourseView sqlCourse = mock(CourseView.class);
        when(sqlCourse.id()).thenReturn("c2");
        when(sqlCourse.title()).thenReturn("SQL");
        when(sqlCourse.images()).thenReturn(null);
        when(courses.getReadableCourseByIds(any(), any())).thenReturn(List.of(javaCourse, sqlCourse));

        when(catalog.readableLessonsByStableIds(anyCollection())).thenReturn(List.of(
                LessonInfo.builder().stableId("l-video").title("Bài 1").lessonType(LessonType.VIDEO).build(),
                LessonInfo.builder().stableId("l-lab").title("Lab 1").lessonType(LessonType.LAB).build()));
        when(catalog.videoLessons(anyCollection())).thenReturn(List.of(
                VideoLessonInfo.builder().lessonId("l-video").duration(605).build()));
        when(labs.estimatedMinutes(anyCollection())).thenReturn(Map.of("l-lab", 25));

        LearningPathView path = new LearningPathView();
        path.setItems(new ArrayList<>(List.of(
                LearningPathItemView.builder().courseId("c1").lessonId("l-video").build(),
                LearningPathItemView.builder().courseId("c2").lessonId("l-lab").build())));

        enricher.enrich("learner-1", path, Set.of("c1"));

        LearningPathItemView video = path.getItems().get(0);
        assertThat(video.getCourseTitle()).isEqualTo("Java nhập môn");
        assertThat(video.getCourseThumbnailUrl()).isEqualTo("https://cdn.example/c1.jpg");
        assertThat(video.getLessonTitle()).isEqualTo("Bài 1");
        assertThat(video.getLessonType()).isEqualTo(LessonType.VIDEO);
        assertThat(video.getDurationMinutes()).isEqualTo(11);
        assertThat(video.getEntitled()).isTrue();

        LearningPathItemView lab = path.getItems().get(1);
        assertThat(lab.getCourseTitle()).isEqualTo("SQL");
        assertThat(lab.getCourseThumbnailUrl()).isNull();
        assertThat(lab.getLessonTitle()).isEqualTo("Lab 1");
        assertThat(lab.getLessonType()).isEqualTo(LessonType.LAB);
        assertThat(lab.getDurationMinutes()).isEqualTo(25);
        assertThat(lab.getEntitled()).isFalse();
    }
}
