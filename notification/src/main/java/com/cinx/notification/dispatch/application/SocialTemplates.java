package com.cinx.notification.dispatch.application;

import static com.cinx.notification.dispatch.application.NotificationLinks.*;
import static com.cinx.notification.dispatch.application.TemplateSupport.*;


/** Copy about reviews, questions, answers and friends. */
final class SocialTemplates {
    NotificationMessage courseReviewCreated(String courseId, String courseTitle, String reviewerName, Double rating) {
        String safeCourseTitle = defaultText(courseTitle, "khóa học của bạn");
        String ratingText = rating == null ? "một đánh giá mới" : String.format("%.1f sao", rating);
        return message(
                NotificationKind.COURSE_REVIEW_CREATED,
                "Đánh giá mới cho khóa học",
                defaultText(reviewerName, "Một học viên") + " đã để lại đánh giá " + ratingText
                        + " cho khóa học \"" + safeCourseTitle + "\".",
                "Đánh giá mới - " + safeCourseTitle,
                paragraphs(defaultText(reviewerName, "Một học viên") + " đã để lại đánh giá " + ratingText
                        + " cho khóa học \"" + safeCourseTitle + "\"."),
                courseId,
                courseAction(courseId),
                metadata("courseId", courseId, "courseTitle", safeCourseTitle, "rating", rating)
        );
    }

    NotificationMessage courseQuestionCreated(String courseId, String courseTitle, String questionId, String questionTitle) {
        String safeCourseTitle = defaultText(courseTitle, "khóa học của bạn");
        String safeQuestionTitle = defaultText(questionTitle, "một câu hỏi mới");
        return message(
                NotificationKind.COURSE_QUESTION_CREATED,
                "Câu hỏi mới trong khóa học",
                "Có câu hỏi mới trong \"" + safeCourseTitle + "\": " + safeQuestionTitle,
                "Câu hỏi mới - " + safeCourseTitle,
                paragraphs("Có câu hỏi mới trong \"" + safeCourseTitle + "\": " + safeQuestionTitle),
                questionId,
                courseAction(courseId) + "/questions/" + questionId,
                metadata("courseId", courseId, "courseTitle", safeCourseTitle, "questionId", questionId)
        );
    }

    NotificationMessage courseAnswerCreated(String courseId, String questionId, String answerId, boolean replyToAnswer) {
        return message(
                NotificationKind.COURSE_ANSWER_CREATED,
                "Phản hồi mới trong Q&A",
                replyToAnswer
                        ? "Có người đã phản hồi câu trả lời của bạn trong Q&A khóa học."
                        : "Có người đã trả lời câu hỏi của bạn trong Q&A khóa học.",
                "Phản hồi mới trong Q&A",
                paragraphs(replyToAnswer
                        ? "Có người đã phản hồi câu trả lời của bạn trong Q&A khóa học."
                        : "Có người đã trả lời câu hỏi của bạn trong Q&A khóa học."),
                answerId,
                courseAction(courseId) + "/questions/" + questionId,
                metadata("courseId", courseId, "questionId", questionId, "answerId", answerId)
        );
    }

    /** Someone asked the learner to be friends; the request waits in the profile's "Bạn bè" tab. */
    NotificationMessage friendRequested(String requestId, String fromUserId, String fromName) {
        String name = defaultText(fromName, "Một bạn học");
        String title = "Lời mời kết bạn";
        String body = name + " muốn kết bạn với bạn. Mở Bạn bè để chấp nhận hoặc từ chối.";
        return message(NotificationKind.FRIEND_REQUEST, title, body, title + " - " + name, paragraphs(body), requestId,
                NotificationLinks.FRIENDS_ACTION, metadata("requestId", requestId, "fromUserId", fromUserId, "fromName", name));
    }

    /** The person the learner asked said yes; they are friends now. */
    NotificationMessage friendAccepted(String requestId, String accepterId, String accepterName) {
        String name = defaultText(accepterName, "Một bạn học");
        String title = "Hai bạn đã là bạn bè";
        String body = name + " đã chấp nhận lời mời kết bạn của bạn. Hẹn gặp nhau ở Campus nhé.";
        return message(NotificationKind.FRIEND_ACCEPTED, title, body, title + " - " + name, paragraphs(body), requestId,
                NotificationLinks.FRIENDS_ACTION, metadata("requestId", requestId, "accepterId", accepterId, "accepterName", name));
    }
}
