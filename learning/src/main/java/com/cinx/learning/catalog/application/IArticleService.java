package com.cinx.learning.catalog.application;

import com.cinx.learning.catalog.application.command.CreateArticleLessonCommand;
import com.cinx.learning.catalog.application.command.UpdateArticleLessonCommand;
import com.cinx.learning.catalog.application.query.ArticleLessonView;

public interface IArticleService {
    ArticleLessonView getArticleByLessonId(String currentUserId, String courseId, String lessonId);
    ArticleLessonView getReadableArticleByLessonId(String currentUserId, String courseId, String lessonId);
    void createArticle(String currentUserId, String courseId, String lessonId, CreateArticleLessonCommand request);
    void updateArticle(String currentUserId, String courseId, String lessonId, UpdateArticleLessonCommand request);

    /**
     * Makes an AI build's PDF the lesson's file and labels the lesson AI-assisted, creating the article when it has none.
     * The caller has checked that the user may edit the lesson. A lesson that already has a file keeps it unless {@code replace}.
     */
    void attachAiFile(String lessonId, String fileKey, String fileName, String fileType, Long fileSize, boolean replace);
}
