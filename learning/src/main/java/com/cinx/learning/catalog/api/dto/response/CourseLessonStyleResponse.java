package com.cinx.learning.catalog.api.dto.response;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.List;
import java.util.Map;

/**
 * source is COZX, TEMPLATE or DEFAULT; version 0 is the owner's default, not stored. assets maps every image key the style
 * names to a signed GET URL that expires in 15 minutes.
 */
public record CourseLessonStyleResponse(JsonNode style, String source, int version, String templateId,
                                        List<OutdatedLesson> outdatedLessons, Map<String, String> assets) {
    public record OutdatedLesson(String lessonId, String title) {
    }
}
