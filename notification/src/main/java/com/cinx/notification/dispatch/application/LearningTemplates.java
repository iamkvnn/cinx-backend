package com.cinx.notification.dispatch.application;

import static com.cinx.notification.dispatch.application.NotificationLinks.*;
import static com.cinx.notification.dispatch.application.TemplateSupport.*;


/** Copy about what a learner or an instructor finished: certificates, a completed course, subtitles and AI lesson builds. */
final class LearningTemplates {
    NotificationMessage certificateRequested(String requestId, String studentName, String courseId, String courseTitle) {
        String safeCourseTitle = defaultText(courseTitle, "khóa học của bạn");
        String safeStudentName = defaultText(studentName, "Một học viên");
        return message(
                NotificationKind.CERTIFICATE_REQUESTED,
                "Yêu cầu cấp chứng chỉ mới",
                safeStudentName + " đã yêu cầu cấp chứng chỉ cho khóa học \"" + safeCourseTitle + "\".",
                "Yêu cầu cấp chứng chỉ - " + safeCourseTitle,
                paragraphs(
                        safeStudentName + " đã yêu cầu cấp chứng chỉ cho khóa học \"" + safeCourseTitle + "\".",
                        "Vui lòng kiểm tra và xử lý yêu cầu trong trang quản lý."
                ),
                requestId,
                "/instructor/certificates/requests/" + requestId,
                metadata("requestId", requestId, "courseId", courseId, "courseTitle", safeCourseTitle)
        );
    }

    /** A submission, a quiz with essays or a rejected course waits in the instructor's inbox; null for an unknown kind. */
    NotificationMessage instructorWork(String kind, String courseId, String courseTitle, String lessonTitle) {
        String course = defaultText(courseTitle, "khóa học của bạn");
        String lesson = lessonTitle == null || lessonTitle.isBlank() ? null : lessonTitle;
        String where = lesson == null ? "trong khóa học \"" + course + "\"" : "\"" + lesson + "\" trong khóa học \"" + course + "\"";
        NotificationKind type;
        String title;
        String body;
        switch (kind == null ? "" : kind) {
            case "ASSIGNMENT_SUBMITTED" -> {
                type = NotificationKind.ASSIGNMENT_SUBMITTED;
                title = "Có bài nộp mới cần chấm";
                body = "Một học viên vừa nộp bài " + where + ". Vào hộp việc để chấm.";
            }
            case "QUIZ_ESSAY_SUBMITTED" -> {
                type = NotificationKind.QUIZ_ESSAY_SUBMITTED;
                title = "Có bài tự luận cần chấm";
                body = "Một học viên vừa nộp bài kiểm tra có câu tự luận trong khóa học \"" + course + "\". Vào hộp việc để chấm.";
            }
            case "COURSE_REJECTED" -> {
                type = NotificationKind.COURSE_REJECTED;
                title = "Khóa học chưa được duyệt";
                body = "Khóa học \"" + course + "\" chưa được duyệt. Xem ghi chú của người duyệt trong hộp việc.";
            }
            default -> {
                return null;
            }
        }
        return message(type, title, body, title + " - " + course, paragraphs(body), courseId, "/instructor/inbox",
                metadata("courseId", courseId, "courseTitle", course));
    }

    NotificationMessage certificateApproved(String requestId, String userName, String courseId,
                                                   String courseTitle, String certificateUrl) {
        String safeCourseTitle = defaultText(courseTitle, "khóa học của bạn");
        String greeting = userName == null || userName.isBlank() ? "Chúc mừng!" : "Chúc mừng " + userName + "!";
        return message(
                NotificationKind.CERTIFICATE_APPROVED,
                "Chứng chỉ đã được duyệt",
                "Chứng chỉ của bạn cho khóa học \"" + safeCourseTitle + "\" đã được duyệt.",
                "Chứng chỉ đã được duyệt - " + safeCourseTitle,
                paragraphs(
                        greeting,
                        "Chứng chỉ của bạn cho khóa học \"" + safeCourseTitle + "\" đã được duyệt.",
                        certificateUrl == null || certificateUrl.isBlank()
                                ? "Bạn có thể xem chứng chỉ trong hồ sơ học tập."
                                : "<a href=\"" + escape(certificateUrl) + "\">Xem chứng chỉ</a>"
                ),
                requestId,
                certificateUrl,
                metadata("requestId", requestId, "courseId", courseId, "courseTitle", safeCourseTitle)
        );
    }

    NotificationMessage courseCompleted(String courseId, String courseTitle) {
        String safeCourseTitle = defaultText(courseTitle, "khóa học");
        return message(
                NotificationKind.COURSE_COMPLETED,
                "Bạn đã hoàn thành khóa học",
                "Chúc mừng bạn đã hoàn thành khóa học \"" + safeCourseTitle + "\".",
                "Hoàn thành khóa học - " + safeCourseTitle,
                paragraphs(
                        "Chúc mừng bạn đã hoàn thành khóa học \"" + safeCourseTitle + "\".",
                        "Hãy tiếp tục duy trì nhịp học và khám phá các khóa học tiếp theo."
                ),
                courseId,
                courseAction(courseId),
                metadata("courseId", courseId, "courseTitle", safeCourseTitle)
        );
    }

    /** An AI subtitle job ended: the track waits for the instructor's review, or the job failed. */
    NotificationMessage subtitleJobFinished(String jobId, String outcome, String displayName, String lessonTitle,
                                                   int warningCount, String actionUrl) {
        String track = defaultText(displayName, "phụ đề");
        String lesson = defaultText(lessonTitle, "bài học");
        boolean failed = "FAILED".equals(outcome);
        String title = failed ? "Tạo phụ đề không thành công" : "Phụ đề cần duyệt";
        String body = failed
                ? "Không tạo được phụ đề «" + track + "» cho bài «" + lesson + "». Bạn có thể thử lại trong trình sửa bài."
                : "Phụ đề «" + track + "» của bài «" + lesson + "» đã xong"
                        + (warningCount > 0 ? ", có " + warningCount + " cảnh báo chất lượng" : "")
                        + ". Học viên chỉ thấy sau khi bạn duyệt.";
        return message(failed ? NotificationKind.SUBTITLE_FAILED : NotificationKind.SUBTITLE_REVIEW, title, body, title, paragraphs(body), jobId, actionUrl,
                metadata("outcome", outcome, "warningCount", warningCount));
    }

    /** An AI lesson build ended: the result waits for the author's review in the editor, or the build failed. */
    NotificationMessage lessonBuildFinished(String buildId, String courseId, String lessonId, String lessonTitle,
                                                   String kind, String outcome) {
        String lesson = defaultText(lessonTitle, "bài học");
        String product = switch (kind == null ? "" : kind) {
            case "READING_PDF" -> "Tài liệu PDF";
            case "SLIDES" -> "Bộ slide";
            default -> "Video";
        };
        boolean failed = "FAILED".equals(outcome);
        String title = failed ? "Tạo bài học bằng AI không thành công" : "Bài học AI đã sẵn sàng để duyệt";
        String body = failed
                ? product + " cho bài «" + lesson + "» không tạo được. Bạn có thể mở trình sửa bài và thử lại."
                : product + " cho bài «" + lesson + "» đã xong. Hãy xem lại trước khi đưa vào bài học.";
        String actionUrl = studioLessonAction(courseId, lessonId)
                + (lessonId == null || lessonId.isBlank() || courseId == null || courseId.isBlank() ? "" : "&ai=open");
        return message(failed ? NotificationKind.AI_LESSON_BUILD_FAILED : NotificationKind.AI_LESSON_BUILD_READY, title, body, title + " - " + lesson, paragraphs(body),
                buildId, actionUrl, metadata("buildId", buildId, "courseId", courseId, "lessonId", lessonId, "kind", kind, "outcome", outcome));
    }
}
