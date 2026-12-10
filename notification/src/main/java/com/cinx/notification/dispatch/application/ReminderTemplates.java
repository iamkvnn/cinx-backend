package com.cinx.notification.dispatch.application;

import static com.cinx.notification.dispatch.application.NotificationLinks.*;
import static com.cinx.notification.dispatch.application.TemplateSupport.*;


/** Copy of the daily-goal and study reminders. */
final class ReminderTemplates {
    NotificationMessage dailyReminder(String goalType, int targetValue, int currentValue, String targetItemId) {
        String message = switch (goalType == null ? "" : goalType) {
            case "XP" -> "Mục tiêu hôm nay của bạn là " + targetValue + " XP. Tiếp tục học nhé.";
            case "LEARNING_ITEMS_COMPLETED" -> "Bạn cần hoàn thành " + targetValue + " nội dung học trong hôm nay.";
            case "VIDEOS_COMPLETED" -> "Bạn cần hoàn thành " + targetValue + " bài học video trong hôm nay.";
            case "QUIZZES_PASSED" -> "Bạn cần vượt qua " + targetValue + " bài quiz trong hôm nay.";
            case "ASSIGNMENTS_SUBMITTED" -> "Bạn cần nộp " + targetValue + " bài tập trong hôm nay.";
            case "SPECIFIC_LESSON_COMPLETED" -> "Bạn có một bài học cần hoàn thành trong hôm nay.";
            default -> "Bạn có một mục tiêu học tập cần hoàn thành trong hôm nay.";
        };
        return message(
                NotificationKind.DAILY_LEARNING_REMINDER,
                "Đừng để mất nhịp học",
                message,
                "Nhắc học hôm nay",
                paragraphs(message, "Mở CINX để tiếp tục tiến độ học tập của bạn."),
                targetItemId,
                targetItemId == null ? "/learning" : "/learning/items/" + targetItemId,
                metadata("goalType", goalType, "targetValue", targetValue, "currentValue", currentValue, "targetItemId", targetItemId)
        );
    }

    /** A study reminder learning already chose and wrote; it is only delivered here. */
    NotificationMessage studyReminder(String reason, String title, String body, String actionUrl, String writtenBy) {
        return message(NotificationKind.STUDY_REMINDER, title, body, title, paragraphs(body), null, actionUrl,
                metadata("reason", reason, "writtenBy", writtenBy));
    }
}
