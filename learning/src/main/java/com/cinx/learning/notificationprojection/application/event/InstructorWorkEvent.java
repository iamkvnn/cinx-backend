package com.cinx.learning.notificationprojection.application.event;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.Instant;
import java.util.List;

/** Work that landed in an instructor's inbox; {@code kind} is an {@code InstructorWorkKind} name. */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class InstructorWorkEvent {
    private String kind;
    private String courseId;
    private String courseTitle;
    /** The assignment's lesson; null for the other kinds. */
    private String lessonTitle;
    private List<String> recipientIds;
    private Instant occurredAt;
}
