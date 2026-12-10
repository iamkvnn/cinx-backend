package com.cinx.learning.enrollment.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.cinx.learning.catalog.application.CatalogLookup;
import com.cinx.learning.catalog.application.query.CourseImageInfo;
import com.cinx.learning.catalog.application.query.CourseInfo;
import com.cinx.learning.enrollment.application.query.InstructorCourseView;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class InstructorLearnerAccessServiceTest {
    @Mock
    private CatalogLookup catalogLookup;
    @Mock
    private EnrollmentAccess enrollmentAccess;
    @InjectMocks
    private InstructorLearnerAccessService service;

    @Test
    void learnerHoldingOneOfTheInstructorsCoursesHasAccess() {
        when(catalogLookup.courseIdsOfInstructor("ins-1")).thenReturn(List.of("c-1", "c-2"));
        when(enrollmentAccess.entitledCourseIds("u-1", List.of("c-1", "c-2"))).thenReturn(Set.of("c-2"));

        assertThat(service.holdsCourseOf("ins-1", "u-1")).isTrue();
    }

    @Test
    void learnerWithoutAnyOfTheCoursesHasNoAccess() {
        when(catalogLookup.courseIdsOfInstructor("ins-1")).thenReturn(List.of("c-1"));
        when(enrollmentAccess.entitledCourseIds("u-1", List.of("c-1"))).thenReturn(Set.of());

        assertThat(service.holdsCourseOf("ins-1", "u-1")).isFalse();
    }

    @Test
    void instructorWithoutCoursesAdmitsNobodyAndSkipsTheEntitlementQuery() {
        when(catalogLookup.courseIdsOfInstructor("ins-0")).thenReturn(List.of());

        assertThat(service.holdsCourseOf("ins-0", "u-1")).isFalse();
        verify(enrollmentAccess, never()).entitledCourseIds(any(), any());
    }

    @Test
    void learnersOfSeveralCoursesAreListedOnce() {
        when(catalogLookup.courseIdsOfInstructor("ins-1")).thenReturn(List.of("c-1", "c-2"));
        when(enrollmentAccess.userIdsOfCourse("c-1")).thenReturn(List.of("u-1", "u-2"));
        when(enrollmentAccess.userIdsOfCourse("c-2")).thenReturn(List.of("u-2", "u-3"));

        assertThat(service.learnerIdsOf("ins-1")).containsExactly("u-1", "u-2", "u-3");
    }

    @Test
    void instructorWithoutCoursesHasNoLearners() {
        when(catalogLookup.courseIdsOfInstructor("ins-0")).thenReturn(List.of());

        assertThat(service.learnerIdsOf("ins-0")).isEmpty();
        verify(enrollmentAccess, never()).userIdsOfCourse(any());
    }

    @Test
    void coursesArePublishedOnesByTitleWithWhatTheUserHolds() {
        when(catalogLookup.courseIdsOfInstructor("ins-1")).thenReturn(List.of("c-1", "c-2", "c-draft", "c-1"));
        when(catalogLookup.publishedCourses(List.of("c-1", "c-2", "c-draft"))).thenReturn(List.of(
                course("c-1", "SQL nâng cao", "https://cdn/sql.png"), course("c-2", "Python cơ bản", null)));
        when(enrollmentAccess.entitledCourseIds("u-1", List.of("c-1", "c-2"))).thenReturn(Set.of("c-2"));

        assertThat(service.coursesOf("ins-1", "u-1")).containsExactly(
                new InstructorCourseView("c-2", "Python cơ bản", null, true),
                new InstructorCourseView("c-1", "SQL nâng cao", "https://cdn/sql.png", false));
    }

    @Test
    void anInstructorWithoutPublishedCoursesListsNoneAndSkipsTheEntitlementQuery() {
        when(catalogLookup.courseIdsOfInstructor("ins-1")).thenReturn(List.of("c-draft"));
        when(catalogLookup.publishedCourses(List.of("c-draft"))).thenReturn(List.of());

        assertThat(service.coursesOf("ins-1", "u-1")).isEmpty();
        verify(enrollmentAccess, never()).entitledCourseIds(any(), any());
    }

    @Test
    void anInstructorWithoutCoursesListsNone() {
        when(catalogLookup.courseIdsOfInstructor("ins-0")).thenReturn(List.of());

        assertThat(service.coursesOf("ins-0", "u-1")).isEmpty();
        verify(catalogLookup, never()).publishedCourses(any());
    }

    @Test
    void aCoursesLearnersLeaveOutItsTeamAndDuplicates() {
        when(catalogLookup.teamOf("c-1")).thenReturn(List.of("ins-1", "ins-2"));
        when(enrollmentAccess.userIdsOfCourse("c-1")).thenReturn(List.of("u-1", "ins-2", "u-2", "u-1", "ins-1"));

        assertThat(service.learnerIdsOfCourse("c-1")).containsExactly("u-1", "u-2");
    }

    private static CourseInfo course(String id, String title, String imageUrl) {
        return CourseInfo.builder().id(id).title(title)
                .images(imageUrl == null ? List.of() : List.of(CourseImageInfo.builder().imageUrl(imageUrl).build()))
                .build();
    }
}
