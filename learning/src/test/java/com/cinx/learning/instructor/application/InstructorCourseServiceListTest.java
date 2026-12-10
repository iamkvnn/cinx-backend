package com.cinx.learning.instructor.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.cinx.common.paging.PageResult;
import com.cinx.learning.catalog.application.CatalogLookup;
import com.cinx.learning.catalog.application.ICourseReadinessService;
import com.cinx.learning.catalog.application.query.CourseDraftInfo;
import com.cinx.learning.catalog.application.query.CourseInfo;
import com.cinx.learning.catalog.application.query.LessonInfo;
import com.cinx.learning.enrollment.application.EnrollmentAccess;
import com.cinx.learning.instructor.application.IInstructorCourseService.CourseQuery;
import com.cinx.learning.instructor.application.query.InstructorCourseRow;
import com.cinx.learning.shared.domain.CoursePublishStatus;
import com.cinx.learning.shared.domain.CourseStatus;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

/** The course list reads drafts, lessons and note counts for all its rows at once, never per course. */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class InstructorCourseServiceListTest {
    @Mock CatalogLookup catalogLookup;
    @Mock EnrollmentAccess enrollmentAccess;
    @Mock IInstructorInboxService inboxService;
    @Mock ICourseReadinessService readinessService;
    @InjectMocks InstructorCourseService service;

    @Test
    void draftsLessonsAndNoteCountsAreReadInBatches() {
        CourseInfo live = course("c1", CourseStatus.PUBLISHED, null);
        CourseInfo returned = course("c2", CourseStatus.DRAFT, CoursePublishStatus.REJECTED);
        CourseDraftInfo draft = mock(CourseDraftInfo.class);
        when(draft.getId()).thenReturn("d2");
        when(catalogLookup.courseIdsOfInstructor("me")).thenReturn(List.of("c1", "c2"));
        when(catalogLookup.courses(anyCollection())).thenReturn(List.of(live, returned));
        when(catalogLookup.draftsOfCourses(List.of("c1", "c2"))).thenReturn(Map.of("c2", draft));
        when(catalogLookup.draftLessonsOfDrafts(List.of("d2"))).thenReturn(Map.of("d2", List.of(mock(LessonInfo.class))));
        when(catalogLookup.publishedLessonsOfCourses(List.of("c1")))
                .thenReturn(Map.of("c1", List.of(mock(LessonInfo.class), mock(LessonInfo.class))));
        when(catalogLookup.sentReviewNoteCounts(anyCollection())).thenReturn(Map.of("c2", 3));
        when(readinessService.lessonsWithContentOf(anyList())).thenReturn(java.util.Set.of());

        PageResult<InstructorCourseRow> page = service.courses("me", new CourseQuery(null, null, null, null, null, false, 1, 20));

        assertThat(page.content()).extracting(InstructorCourseRow::id, InstructorCourseRow::lessonCount)
                .containsExactlyInAnyOrder(org.assertj.core.groups.Tuple.tuple("c1", 2), org.assertj.core.groups.Tuple.tuple("c2", 1));
        verify(catalogLookup, never()).draftOfCourse(any());
        verify(catalogLookup, never()).draftLessons(any());
        verify(catalogLookup, never()).publishedLessons(any());
        verify(catalogLookup, never()).sentReviewNoteCount(any());
    }

    @Test
    void onlyTheCoursesOfTheRequestedPageGetTheirRowLookups() {
        CourseInfo a = course("c1", CourseStatus.PUBLISHED, null);
        CourseInfo b = course("c2", CourseStatus.PUBLISHED, null);
        CourseInfo c = course("c3", CourseStatus.PUBLISHED, null);
        when(catalogLookup.courseIdsOfInstructor("me")).thenReturn(List.of("c1", "c2", "c3"));
        when(catalogLookup.courses(anyCollection())).thenReturn(List.of(a, b, c));
        when(catalogLookup.draftsOfCourses(any())).thenReturn(Map.of());
        when(catalogLookup.publishedLessonsOfCourses(any())).thenReturn(Map.of());
        when(catalogLookup.sentReviewNoteCounts(anyCollection())).thenReturn(Map.of());

        PageResult<InstructorCourseRow> page = service.courses("me",
                new CourseQuery(null, null, null, null, IInstructorCourseService.CourseSort.TITLE, true, 2, 2));

        assertThat(page.content()).extracting(InstructorCourseRow::id).containsExactly("c3");
        assertThat(page.totalElements()).isEqualTo(3);
        verify(catalogLookup).draftsOfCourses(List.of("c3"));
        verify(catalogLookup, never()).draftsOfCourses(List.of("c1", "c2", "c3"));
    }

    private static CourseInfo course(String id, CourseStatus status, CoursePublishStatus publishStatus) {
        CourseInfo course = mock(CourseInfo.class);
        when(course.getId()).thenReturn(id);
        when(course.getTitle()).thenReturn("Course " + id);
        when(course.getInstructorId()).thenReturn("me");
        when(course.getStatus()).thenReturn(status);
        when(course.getPublishStatus()).thenReturn(publishStatus);
        return course;
    }
}
