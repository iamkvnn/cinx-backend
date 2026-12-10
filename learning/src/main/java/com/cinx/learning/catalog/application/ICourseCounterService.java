package com.cinx.learning.catalog.application;

/** The counters other features feed into a course, and the replay of what recommendation knows about the catalog. */
public interface ICourseCounterService {
    void updateCourseRating(String courseId, Double rating);

    void updateCourseRatingStats(String courseId, Double rating, long ratingCount);

    void increaseEnrollmentCount(String courseId);

    void replayRecommendationEvents();
}
