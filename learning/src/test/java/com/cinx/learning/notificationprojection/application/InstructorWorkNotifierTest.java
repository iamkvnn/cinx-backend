package com.cinx.learning.notificationprojection.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import com.cinx.learning.catalog.application.CatalogLookup;
import com.cinx.learning.catalog.application.ICourseCollaborationService;
import com.cinx.learning.catalog.application.query.CourseInfo;
import com.cinx.learning.notificationprojection.application.event.InstructorWorkEvent;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class InstructorWorkNotifierTest {
    private static final Instant NOW = Instant.parse("2026-12-20T10:00:00Z");

    private final LearningNotifications notifications = mock(LearningNotifications.class);
    private final ICourseCollaborationService collaboration = mock(ICourseCollaborationService.class);
    private final CatalogLookup catalog = mock(CatalogLookup.class);
    private final InstructorWorkNotifier notifier =
            new InstructorWorkNotifier(notifications, collaboration, catalog, Clock.fixed(NOW, ZoneOffset.UTC));

    @Test
    void workIsSentToTheCoursesActiveInstructorsWithTheCourseAndLessonTitles() {
        when(collaboration.activeInstructorIds("c1")).thenReturn(List.of("owner", "co"));
        when(catalog.courses(List.of("c1"))).thenReturn(List.of(CourseInfo.builder().id("c1").title("SQL cơ bản").build()));

        notifier.notify(InstructorWorkKind.ASSIGNMENT_SUBMITTED, "c1", "Thiết kế lược đồ");

        ArgumentCaptor<InstructorWorkEvent> sent = ArgumentCaptor.forClass(InstructorWorkEvent.class);
        verify(notifications).publishInstructorWork(sent.capture());
        InstructorWorkEvent event = sent.getValue();
        assertThat(event.getKind()).isEqualTo("ASSIGNMENT_SUBMITTED");
        assertThat(event.getCourseId()).isEqualTo("c1");
        assertThat(event.getCourseTitle()).isEqualTo("SQL cơ bản");
        assertThat(event.getLessonTitle()).isEqualTo("Thiết kế lược đồ");
        assertThat(event.getRecipientIds()).containsExactly("owner", "co");
        assertThat(event.getOccurredAt()).isEqualTo(NOW);
    }

    @Test
    void aCourseWithNoActiveInstructorOrNoIdSendsNothing() {
        when(collaboration.activeInstructorIds("c1")).thenReturn(List.of());

        notifier.notify(InstructorWorkKind.QUIZ_ESSAY_SUBMITTED, "c1", null);
        notifier.notify(InstructorWorkKind.COURSE_REJECTED, null, null);

        verifyNoInteractions(notifications);
        verify(collaboration).activeInstructorIds("c1");
        verifyNoMoreInteractions(collaboration);
    }
}
