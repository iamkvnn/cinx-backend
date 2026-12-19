package com.cinx.learning.catalog.domain;

import com.cinx.learning.shared.domain.LessonType;

/** Where a lesson sits, published or not: its titles and the course it belongs to (through its draft when it has no published copy). */
public record LessonPlace(String stableId, String id, String title, String sectionTitle, String courseId, LessonType type) {
}
