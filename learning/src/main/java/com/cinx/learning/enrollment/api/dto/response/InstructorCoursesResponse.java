package com.cinx.learning.enrollment.api.dto.response;

import java.util.List;

public record InstructorCoursesResponse(List<Course> courses) {
    public record Course(String courseId, String title, String thumbnailUrl, boolean enrolled) {
    }
}
