package com.cinx.learning.notificationprojection.application;

import com.cinx.learning.catalog.application.CatalogLookup;
import com.cinx.learning.catalog.application.ICourseCollaborationService;
import com.cinx.learning.catalog.application.query.CourseInfo;
import com.cinx.learning.notificationprojection.application.event.InstructorWorkEvent;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Instant;
import java.util.List;

/** Tells a course's active instructors, in the caller's transaction, that work landed in their inbox. */
@Component
@RequiredArgsConstructor
public class InstructorWorkNotifier {
    private final LearningNotifications notifications;
    private final ICourseCollaborationService collaboration;
    private final CatalogLookup catalogLookup;
    private final Clock clock;

    /** {@code lessonTitle} names the assignment's lesson and may be null; nobody to tell means nothing is sent. */
    public void notify(InstructorWorkKind kind, String courseId, String lessonTitle) {
        if (courseId == null) {
            return;
        }
        List<String> recipients = collaboration.activeInstructorIds(courseId);
        if (recipients == null || recipients.isEmpty()) {
            return;
        }
        String courseTitle = catalogLookup.courses(List.of(courseId)).stream().findFirst().map(CourseInfo::getTitle).orElse(null);
        notifications.publishInstructorWork(InstructorWorkEvent.builder()
                .kind(kind.name())
                .courseId(courseId)
                .courseTitle(courseTitle)
                .lessonTitle(lessonTitle)
                .recipientIds(recipients)
                .occurredAt(Instant.now(clock))
                .build());
    }
}
