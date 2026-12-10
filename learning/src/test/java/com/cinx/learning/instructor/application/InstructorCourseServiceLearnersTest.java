package com.cinx.learning.instructor.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.cinx.common.dto.ApiResponse;
import com.cinx.common.paging.PageResult;
import com.cinx.learning.catalog.application.InstructorDirectory;
import com.cinx.learning.catalog.application.query.UserView;
import com.cinx.learning.instructor.application.IInstructorCourseService.LearnerFilter;
import com.cinx.learning.instructor.application.IInstructorCourseService.LearnerQuery;
import com.cinx.learning.instructor.application.IInstructorCourseService.LearnerSort;
import com.cinx.learning.instructor.application.query.CourseLearnersView;
import com.cinx.learning.shared.application.LearningAuthorizationService;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;

/** The learner list is one page of the read model; names come from the user service only when missing or stale. */
@ExtendWith(MockitoExtension.class)
class InstructorCourseServiceLearnersTest {
    static final LocalDateTime NOW = LocalDateTime.of(2026, 11, 29, 3, 0);

    @Mock CourseLearnerRows learnerRows;
    @Mock LearningAuthorizationService authorizationService;
    @Mock InstructorDirectory userService;
    @Spy Clock clock = Clock.fixed(Instant.parse("2026-11-29T03:00:00Z"), ZoneOffset.UTC);
    @InjectMocks InstructorCourseService service;

    @Test
    void thePageAndItsCountsComeFromTheReadModelAndOnlyStaleNamesAreRead() {
        CourseLearnerRows.Stored known = stored("u1", "An", NOW.minusHours(2));
        CourseLearnerRows.Stored unread = stored("u2", null, null);
        when(learnerRows.search("c1", "", LearnerFilter.ACTIVE, NOW.minusDays(14), LearnerSort.PROGRESS, false, 2, 20))
                .thenReturn(new PageResult<>(List.of(known, unread), 2, 20, 41));
        when(learnerRows.totals("c1", NOW.minusDays(14), NOW.minusDays(30))).thenReturn(new CourseLearnerRows.Totals(50, 10, 5, 3));
        UserView binh = org.mockito.Mockito.mock(UserView.class);
        when(binh.userId()).thenReturn("u2");
        when(binh.name()).thenReturn("Bình Đỗ");
        when(userService.getInstructorsByIds(List.of("u2"))).thenReturn(new ApiResponse<>(true, "ok", List.of(binh)));

        CourseLearnersView view = service.learners("me", "c1", new LearnerQuery(null, LearnerFilter.ACTIVE, LearnerSort.PROGRESS, false, 2, 20));

        assertThat(view.items()).extracting(CourseLearnersView.Row::name).containsExactly("An", "Bình Đỗ");
        assertThat(view.counts()).isEqualTo(new CourseLearnersView.Counts(50, 35, 10, 5));
        assertThat(view.newInLast30Days()).isEqualTo(3);
        assertThat(view.page().totalPages()).isEqualTo(3);
        verify(learnerRows).name(eq("c1"), eq("u2"), eq("Bình Đỗ"), eq("binh do"), any(), eq(NOW));
        verify(learnerRows, never()).userIdsWithoutName(anyString());
    }

    @Test
    void aSearchFirstReadsTheNamesNeverReadThenMatchesTheFoldedNeedle() {
        when(learnerRows.userIdsWithoutName("c1")).thenReturn(List.of());
        when(learnerRows.search(eq("c1"), eq("do"), any(), any(), any(), anyBoolean(), anyInt(), anyInt()))
                .thenReturn(new PageResult<>(List.of(), 1, 20, 0));
        when(learnerRows.totals(anyString(), any(), any())).thenReturn(new CourseLearnerRows.Totals(0, 0, 0, 0));

        CourseLearnersView view = service.learners("me", "c1", new LearnerQuery(" Đỗ ", null, null, true, 1, 20));

        verify(learnerRows).userIdsWithoutName("c1");
        assertThat(view.items()).isEmpty();
    }

    private static CourseLearnerRows.Stored stored(String userId, String name, LocalDateTime checkedAt) {
        return new CourseLearnerRows.Stored(new CourseLearnersView.Row(userId, name, null, NOW.minusDays(40), 50, 5, 10, 7.0,
                NOW.minusDays(1), 600, CourseLearnersView.CertificateState.NONE, null), checkedAt);
    }
}
