package com.cinx.learning.catalog.application;

import com.cinx.learning.catalog.application.command.CreateVideoLessonCommand;
import com.cinx.learning.catalog.application.command.UpdateVideoLessonCommand;
import com.cinx.learning.catalog.application.query.LectureVideoView;
import com.cinx.learning.catalog.application.query.VideoLessonView;

public interface IVideoService {
        VideoLessonView getVideoByLessonId(String currentUserId, String courseId, String lessonId);
        VideoLessonView getReadableVideoByLessonId(String currentUserId, String courseId, String lessonId);
        /** The video a campus lecture plays, with no viewer check: the calling service decides who receives it. */
        LectureVideoView getLectureVideo(String courseId, String lessonId);
        void createVideo(String currentUserId, String courseId, String lessonId, CreateVideoLessonCommand request);
        void updateVideo(String currentUserId, String courseId, String lessonId, UpdateVideoLessonCommand request);

        /**
         * Makes an AI build's video the lesson's video and labels the lesson AI-assisted, creating the video when it has none.
         * Starts no automatic subtitle job: the build brings its own subtitles. The caller has checked that the user may
         * edit the lesson. A lesson that already has a video keeps it unless {@code replace}.
         */
        void attachAiVideo(String lessonId, String fileKey, String fileName, String fileType, Long fileSize,
                           Integer durationSeconds, boolean replace);
}
