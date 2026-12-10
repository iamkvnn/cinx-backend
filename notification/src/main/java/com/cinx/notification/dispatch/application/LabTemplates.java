package com.cinx.notification.dispatch.application;

import static com.cinx.notification.dispatch.application.NotificationLinks.*;
import static com.cinx.notification.dispatch.application.TemplateSupport.*;


/** Copy about lab machines and lab release reviews. */
final class LabTemplates {
    NotificationMessage labSessionReady(String sessionId, String courseId, String lessonId, String lessonTitle) {
        String lesson = defaultText(lessonTitle, "bài lab");
        String title = "Máy lab đã sẵn sàng";
        String body = "Đến lượt bạn: máy cho \"" + lesson + "\" đã bật. Vào làm ngay, thời gian của phiên đã bắt đầu tính.";
        return message(NotificationKind.LAB_SESSION_READY, title, body, title + " - " + lesson, paragraphs(body), sessionId, lessonAction(courseId, lessonId),
                metadata("sessionId", sessionId, "courseId", courseId, "lessonId", lessonId));
    }

    NotificationMessage labSessionEnding(String sessionId, String courseId, String lessonId, String lessonTitle, int minutesLeft) {
        String lesson = defaultText(lessonTitle, "bài lab");
        String title = "Máy lab còn " + minutesLeft + " phút";
        String body = minutesLeft <= 2
                ? "Máy của \"" + lesson + "\" sắp hết giờ. Nộp bài ngay để không mất lần làm này."
                : "Máy của \"" + lesson + "\" còn " + minutesLeft + " phút. Hết giờ, máy và mọi tệp trong máy bị xoá: nộp bài hoặc tải thư mục về trước.";
        return message(NotificationKind.LAB_SESSION_ENDING, title, body, title + " - " + lesson, paragraphs(body), sessionId, lessonAction(courseId, lessonId),
                metadata("sessionId", sessionId, "courseId", courseId, "lessonId", lessonId, "minutesLeft", minutesLeft));
    }

    NotificationMessage labReviewDecided(String releaseId, String courseId, String lessonId, String lessonTitle, boolean approved, String reason) {
        String lesson = defaultText(lessonTitle, "bài lab");
        String title = approved ? "Bài lab đã được duyệt" : "Bài lab chưa được duyệt";
        String body = approved
                ? "Bản phát hành của \"" + lesson + "\" đã được duyệt; học viên giờ dùng bản này."
                : "Bản phát hành của \"" + lesson + "\" bị từ chối: " + defaultText(reason, "không có lý do") + " Học viên vẫn dùng bản trước.";
        return message(approved ? NotificationKind.LAB_REVIEW_APPROVED : NotificationKind.LAB_REVIEW_REJECTED, title, body, title + " - " + lesson, paragraphs(body), releaseId,
                studioLessonAction(courseId, lessonId), metadata("releaseId", releaseId, "courseId", courseId, "lessonId", lessonId));
    }
}
