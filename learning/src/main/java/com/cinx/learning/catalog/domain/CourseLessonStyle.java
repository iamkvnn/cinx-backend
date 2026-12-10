package com.cinx.learning.catalog.domain;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;

/** The stored lesson style of a course; a course with no row uses the default of its owner's brand kit (version 0). */
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class CourseLessonStyle {
    private String courseId;
    /** Raised by one on every save; builds remember the version they were made with. */
    private int version;
    private LessonStyleSource source;
    /** The style as JSON, after the schema and contrast checks. */
    private String specJson;
    private String templateId;
    private String updatedBy;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
