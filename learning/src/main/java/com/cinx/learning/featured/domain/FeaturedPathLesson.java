package com.cinx.learning.featured.domain;

/** One published lesson curated into a featured path, ordered like a learner path item. */
public record FeaturedPathLesson(String courseId, String lessonId, Integer orderIndex, String phase) {
}
