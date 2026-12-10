package com.cinx.notification.dispatch.application;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;

/** Where a notification takes the reader in the web app. */
final class NotificationLinks {
    static final String FRIENDS_ACTION = "/user-profile?tab=friends";

    private NotificationLinks() {
    }

    static String lessonAction(String courseId, String lessonId) {
        if (courseId == null || courseId.isBlank()) {
            return "/learning";
        }
        return "/learning/" + courseId + (lessonId == null || lessonId.isBlank() ? "" : "?lessonId=" + URLEncoder.encode(lessonId, StandardCharsets.UTF_8));
    }

    static String studioLessonAction(String courseId, String lessonId) {
        if (courseId == null || courseId.isBlank()) {
            return "/instructor/courses";
        }
        return "/instructor/courses/" + courseId + "/edit" + (lessonId == null || lessonId.isBlank() ? "" : "?lesson=" + URLEncoder.encode(lessonId, StandardCharsets.UTF_8));
    }

    static String courseAction(String courseId) {
        return courseId == null || courseId.isBlank() ? "/courses" : "/courses/" + courseId;
    }

    static String campusAction(String zoneId) {
        return zoneId == null || zoneId.isBlank() ? "/campus" : "/campus?zone=" + URLEncoder.encode(zoneId, StandardCharsets.UTF_8);
    }
}
