package com.cinx.learning.catalog.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.cinx.learning.catalog.application.mapper.LessonMapper;
import com.cinx.learning.catalog.application.query.CourseCurriculumView;
import com.cinx.learning.catalog.application.query.LessonView;
import com.cinx.learning.catalog.domain.Course;
import com.cinx.learning.catalog.domain.CourseDraft;
import com.cinx.learning.catalog.domain.Lesson;
import com.cinx.learning.catalog.domain.LessonRepository;
import com.cinx.learning.catalog.domain.Section;
import com.cinx.learning.catalog.domain.SectionRepository;
import com.cinx.learning.catalog.domain.VideoLesson;
import com.cinx.learning.catalog.domain.VideoLessonRepository;
import com.cinx.learning.shared.domain.LessonType;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

/** The draft curriculum carries each video's length, read by the lesson's stable id in one query. */
@ExtendWith(MockitoExtension.class)
class CurriculumServiceDraftDurationsTest {
    @Mock SectionRepository sectionRepository;
    @Mock LessonRepository lessonRepository;
    @Mock VideoLessonRepository videoLessonRepository;
    @Mock ICourseDraftService courseDraftService;
    @Mock ICourseAccessService courseAccessService;
    @Mock LessonMapper lessonMapper;
    @InjectMocks CurriculumService service;

    @Test
    void aDraftVideoLessonComesWithItsSeconds() {
        Course course = new Course();
        course.setId("c1");
        CourseDraft draft = mock(CourseDraft.class);
        when(draft.getId()).thenReturn("d1");
        Section section = mock(Section.class);
        when(section.getId()).thenReturn("section-row");
        // row id and stable id differ on purpose: the video is found by the stable id
        Lesson video = Lesson.builder().stableId("lesson-stable").lessonType(LessonType.VIDEO).sectionId("section-row").build();
        video.setId("lesson-row");
        VideoLesson stored = mock(VideoLesson.class);
        when(stored.getLessonId()).thenReturn("lesson-stable");
        when(stored.getDuration()).thenReturn(754);
        when(courseAccessService.ensureManageableCourse("me", "c1")).thenReturn(course);
        when(courseDraftService.findDraft(course)).thenReturn(Optional.of(draft));
        when(sectionRepository.findDraftByDraft("d1")).thenReturn(List.of(section));
        when(lessonRepository.findDraftByDraft("d1")).thenReturn(List.of(video));
        when(lessonMapper.toResponse(any(Lesson.class)))
                .thenReturn(new LessonView("lesson-stable", "Intro", null, LessonType.VIDEO, 0, false, List.of(), null, null, null));
        when(videoLessonRepository.findAllByLessonIdIn(List.of("lesson-stable"))).thenReturn(List.of(stored));

        CourseCurriculumView curriculum = service.getEditableDraftCurriculum("me", "c1");

        assertThat(curriculum.sections().get(0).lessons()).extracting(LessonView::videoDurationSeconds).containsExactly(754);
    }
}
