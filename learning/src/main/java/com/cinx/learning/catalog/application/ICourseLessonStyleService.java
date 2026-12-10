package com.cinx.learning.catalog.application;

import com.cinx.learning.catalog.application.command.SaveLessonStyleCommand;
import com.cinx.learning.catalog.application.query.CourseLessonStyleView;
import com.cinx.learning.catalog.application.query.LessonStyleSnapshot;
import com.fasterxml.jackson.databind.JsonNode;

/** The lesson style of a course (BR-AIS-03): read by its team, changed by its OWNER and MANAGER (BR-AIS-04). */
public interface ICourseLessonStyleService {
    /** For OWNER, MANAGER and EDITOR (and an admin); anyone else gets 404. */
    CourseLessonStyleView get(String currentUserId, String courseId);

    /** OWNER and MANAGER only, and not while the course waits for review; stores version + 1. */
    CourseLessonStyleView save(String currentUserId, String courseId, SaveLessonStyleCommand command);

    /** A style checked against the schema with every colour pair raised to WCAG AA; stores nothing. */
    JsonNode check(JsonNode spec);

    /** What a build of the course starts with: the stored style, or the owner's default. No access check: the caller has made one. */
    LessonStyleSnapshot snapshot(String courseId);
}
