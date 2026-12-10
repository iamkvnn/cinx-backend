package com.cinx.learning.catalog.application;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.List;
import java.util.Optional;

/** Port: an AI lesson draft as the assistant keeps it. The draft is the assistant's data; learning reads it only to export. */
public interface LessonDraftSource {
    /** The draft, or empty when the assistant knows no open draft with this id; an outage throws UpstreamCallException. */
    Optional<Snapshot> find(String draftId);

    /**
     * {@code layoutSet} is the lesson's own layout set when the author made one (BR-AIS-29), else null; it is opaque here
     * and only checked when an export puts it in the style snapshot.
     */
    record Snapshot(String id, String courseId, String lessonId, String lessonType, String language, String voice,
                    int version, List<JsonNode> scenes, JsonNode layoutSet) {
        public Snapshot(String id, String courseId, String lessonId, String lessonType, String language, String voice,
                        int version, List<JsonNode> scenes) {
            this(id, courseId, lessonId, lessonType, language, voice, version, scenes, null);
        }
    }
}
