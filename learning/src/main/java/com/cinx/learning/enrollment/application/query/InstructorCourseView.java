package com.cinx.learning.enrollment.application.query;

/** A published course an instructor teaches, and whether one given user holds it; the campus lists these per zone. */
public record InstructorCourseView(String courseId, String title, String thumbnailUrl, boolean enrolled) {
}
