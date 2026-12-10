package com.cinx.learning.catalog.application;

import com.cinx.common.exception.NotFoundException;
import com.cinx.learning.catalog.domain.VideoLesson;
import com.cinx.learning.catalog.domain.VideoLessonRepository;
import com.cinx.learning.shared.domain.LessonType;

/** The video-lesson checks the subtitle job and track services both make before touching a subtitle. */
final class SubtitleLessons {

    private SubtitleLessons() {
    }

    static VideoLesson require(VideoLessonRepository videos, String lessonId) {
        return videos.findByLessonId(lessonId)
                .orElseThrow(() -> new NotFoundException("Video lesson not found for lessonId: " + lessonId));
    }

    /** The user must manage the course; the lesson must be a video lesson with a video row. */
    static VideoLesson requireInstructor(ILessonService lessons, VideoLessonRepository videos,
                                         String currentUserId, String courseId, String lessonId) {
        lessons.ensureLessonInstructor(currentUserId, courseId, lessonId, LessonType.VIDEO);
        return require(videos, lessonId);
    }
}
