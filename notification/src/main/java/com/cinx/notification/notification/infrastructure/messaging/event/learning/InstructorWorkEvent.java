package com.cinx.notification.notification.infrastructure.messaging.event.learning;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.Instant;
import java.util.List;

/**
 * Work that landed in an instructor's inbox: a submitted assignment, a quiz with essays to grade, or a course the
 * reviewer rejected. {@code kind} is ASSIGNMENT_SUBMITTED, QUIZ_ESSAY_SUBMITTED or COURSE_REJECTED; the learning service
 * already chose the course's active instructors as {@code recipientIds}.
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class InstructorWorkEvent {
    private String kind;
    private String courseId;
    private String courseTitle;
    /** The assignment's lesson; absent for the other kinds. */
    private String lessonTitle;
    private List<String> recipientIds;
    private Instant occurredAt;
}
