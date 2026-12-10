package com.cinx.learning.lab.application;

import com.cinx.learning.catalog.application.CatalogLookup;
import com.cinx.learning.catalog.application.query.LessonInfo;
import com.cinx.learning.lab.application.event.LabReviewDecided;
import com.cinx.learning.lab.application.event.LabSessionEnding;
import com.cinx.learning.lab.application.event.LabSessionReady;
import com.cinx.learning.lab.domain.LabLesson;
import com.cinx.learning.lab.domain.LabLessonRepository;
import com.cinx.learning.lab.domain.LabRelease;
import com.cinx.learning.lab.domain.LabSession;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;

/** Fills the lab notifications with the course and the lesson's title (the draft's newer title wins), then hands them to the port. */
@Component
@RequiredArgsConstructor
class LabNotificationEvents {
    private final LabNotifications notifications;
    private final LabLessonRepository labs;
    private final CatalogLookup catalog;
    private final Clock clock;

    /** Only a learner who waited in the queue is told: one who started at once is watching the page */
    void readyAfterQueue(LabSession session) {
        if (session.getPurpose() != LabSession.Purpose.LEARN || session.getStartingAt() == null || !session.getStartingAt().isAfter(session.getQueuedAt())) {
            return;
        }
        Lesson lesson = lesson(session.getLessonId());
        notifications.sessionReady(new LabSessionReady(session.getUserId(), session.getId(), session.getLessonId(), lesson.courseId(), lesson.title(),
                instant(session.getExpiresAt()), Instant.now(clock)));
    }

    void ending(LabSession session, int minutesLeft) {
        Lesson lesson = lesson(session.getLessonId());
        notifications.sessionEnding(new LabSessionEnding(session.getUserId(), session.getId(), session.getLessonId(), lesson.courseId(), lesson.title(),
                minutesLeft, instant(session.getExpiresAt()), Instant.now(clock)));
    }

    void reviewDecided(LabRelease release, boolean approved, String reason) {
        if (release.getReviewSubmittedBy() == null) {
            return;
        }
        Lesson lesson = lesson(release.getLessonId());
        notifications.reviewDecided(new LabReviewDecided(release.getReviewSubmittedBy(), release.getLessonId(), lesson.courseId(), lesson.title(),
                release.getId(), approved ? "APPROVED" : "REJECTED", approved ? null : reason, Instant.now(clock)));
    }

    private record Lesson(String courseId, String title) {
    }

    private Lesson lesson(String lessonId) {
        String courseId = labs.findById(lessonId).map(LabLesson::getCourseId).orElse("");
        String title = catalog.draftOfCourse(courseId)
                .flatMap(draft -> catalog.draftLessons(draft.getId()).stream().filter(l -> lessonId.equals(l.getStableId())).findFirst())
                .or(() -> catalog.readableLessons(courseId).stream().filter(l -> lessonId.equals(l.getStableId())).findFirst())
                .map(LessonInfo::getTitle)
                .orElse("Bài lab");
        return new Lesson(courseId, title);
    }

    private Instant instant(LocalDateTime time) {
        return time == null ? Instant.now(clock) : time.atZone(clock.getZone()).toInstant();
    }
}
