package com.cinx.learning.catalog.application.event;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.JsonNode;

import java.util.List;

/**
 * learning.lesson.build.requested: one export of an AI lesson draft, for the render worker; kind VOICE_SAMPLE speaks one
 * sentence with an instructor's own voice. {@code voiceSampleKey} is set only when {@code voice} is "own". {@code style} is
 * the course's lesson style when the build started (BR-AIS-09); null draws the Cinx default.
 */
public record LessonBuildRequestedEvent(
        String buildId,
        String courseId,
        String lessonId,
        String kind,
        String language,
        String voice,
        String voiceSampleKey,
        String lessonTitle,
        int draftVersion,
        List<JsonNode> scenes,
        OutputKeys outputKeys,
        JsonNode style
) {
    /** A build with no style: the voice preview, which draws no page. */
    public LessonBuildRequestedEvent(String buildId, String courseId, String lessonId, String kind, String language, String voice,
                                     String voiceSampleKey, String lessonTitle, int draftVersion, List<JsonNode> scenes,
                                     OutputKeys outputKeys) {
        this(buildId, courseId, lessonId, kind, language, voice, voiceSampleKey, lessonTitle, draftVersion, scenes, outputKeys, null);
    }

    /** The keys the worker writes, one per file the kind makes. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record OutputKeys(String pdf, String video, String subtitles, String pptx, String audio) {
    }
}
