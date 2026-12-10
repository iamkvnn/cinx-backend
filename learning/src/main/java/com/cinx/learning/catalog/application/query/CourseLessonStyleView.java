package com.cinx.learning.catalog.application.query;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.List;
import java.util.Map;

/**
 * The style a course uses. A course with no stored style gets the default of its owner's brand kit, version 0 and source
 * DEFAULT. {@code assets} maps every image key the style names to a short-lived GET URL.
 */
public record CourseLessonStyleView(JsonNode style, String source, int version, String templateId, List<OutdatedLesson> outdatedLessons,
                                    Map<String, String> assets) {
    /** A lesson whose attached AI export was made with another style version. */
    public record OutdatedLesson(String lessonId, String title) {
    }
}
