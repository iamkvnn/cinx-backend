package com.cinx.learning.catalog.application;

import com.cinx.learning.catalog.application.event.LessonDeletedEvent;
import com.cinx.learning.catalog.application.mapper.LessonMapper;
import com.cinx.learning.catalog.domain.Course;
import com.cinx.learning.catalog.domain.CourseDraft;
import com.cinx.learning.catalog.domain.CourseRepository;
import com.cinx.learning.catalog.domain.Lesson;
import com.cinx.learning.catalog.domain.LessonRepository;
import com.cinx.learning.catalog.domain.Section;
import com.cinx.learning.catalog.domain.SectionRepository;
import com.cinx.learning.progress.application.IPrerequisiteService;
import com.cinx.learning.shared.domain.LessonType;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** learning.lesson.deleted carries the stable id, never the row id: the assistant drops the draft keyed by it. */
class LessonDeletedEventTest {
    private static Lesson lesson(String rowId, String stableId, LessonType type) {
        Lesson lesson = Lesson.builder().stableId(stableId).lessonType(type).build();
        lesson.setId(rowId);
        return lesson;
    }

    @Test
    void deletingALessonPublishesTheEventWithItsStableId() {
        CourseRepository courses = mock(CourseRepository.class);
        LessonRepository lessons = mock(LessonRepository.class);
        ISectionService sections = mock(ISectionService.class);
        CourseEvents events = mock(CourseEvents.class);
        LessonService service = new LessonService(courses, lessons, mock(SectionRepository.class), mock(ICourseDraftService.class),
                sections, mock(LessonMapper.class), mock(IPrerequisiteService.class), mock(ICourseAccessService.class), events);
        when(courses.findById("c1")).thenReturn(Optional.of(Course.builder().id("c1").build()));
        Section section = new Section();
        section.setId("section-row");
        when(sections.editableSection("c1", "section-stable")).thenReturn(section);
        when(lessons.findBySectionAndStableId("section-row", "lesson-stable"))
                .thenReturn(Optional.of(lesson("lesson-row", "lesson-stable", LessonType.VIDEO)));

        service.deleteLesson("owner-1", "c1", "section-stable", "lesson-stable");

        verify(events).publishLessonDeleted(new LessonDeletedEvent("c1", "lesson-stable", "VIDEO"));
    }

    @Test
    void deletingASectionAnnouncesEveryLessonInIt() {
        CourseRepository courses = mock(CourseRepository.class);
        ICourseDraftService drafts = mock(ICourseDraftService.class);
        SectionRepository sections = mock(SectionRepository.class);
        LessonRepository lessons = mock(LessonRepository.class);
        CourseEvents events = mock(CourseEvents.class);
        SectionService service = new SectionService(courses, drafts, sections, lessons, mock(com.cinx.learning.catalog.application.mapper.SectionMapper.class),
                mock(ICourseAccessService.class), events);
        Course course = Course.builder().id("c1").build();
        when(courses.findById("c1")).thenReturn(Optional.of(course));
        CourseDraft draft = new CourseDraft();
        draft.setId("draft-1");
        when(drafts.getOrCreateDraft(course)).thenReturn(draft);
        Section section = new Section();
        section.setId("section-row");
        section.setLessons(new ArrayList<>());
        when(sections.findDraftSection("draft-1", "section-stable")).thenReturn(Optional.of(section));
        when(lessons.findBySectionIdsForUpdate(List.of("section-row"))).thenReturn(List.of(
                lesson("row-a", "stable-a", LessonType.VIDEO), lesson("row-b", "stable-b", LessonType.QUIZ)));

        service.deleteSection("owner-1", "c1", "section-stable");

        verify(events).publishLessonDeleted(new LessonDeletedEvent("c1", "stable-a", "VIDEO"));
        verify(events).publishLessonDeleted(new LessonDeletedEvent("c1", "stable-b", "QUIZ"));
    }
}
