package com.cinx.notification.dispatch.application;

import static com.cinx.notification.dispatch.application.NotificationLinks.*;
import static com.cinx.notification.dispatch.application.TemplateSupport.*;


/** Copy about a course being published, reviewed or shared with a collaborator. */
final class CourseTemplates {
    NotificationMessage coursePublishedForInstructor(String courseId, String courseTitle, String instructorName) {
        String title = "Khóa học đã được xuất bản";
        String safeCourseTitle = defaultText(courseTitle, "khóa học của bạn");
        String name = defaultText(instructorName, "giảng viên");
        return message(
                NotificationKind.COURSE_PUBLISHED,
                title,
                "Khóa học \"" + safeCourseTitle + "\" đã được duyệt và xuất bản.",
                title + " - " + safeCourseTitle,
                paragraphs(
                        "Xin chào " + name + ",",
                        "Khóa học \"" + safeCourseTitle + "\" đã được quản trị viên duyệt và hiện đã được xuất bản.",
                        "Người học đã có thể truy cập nội dung mới nhất của khóa học."
                ),
                courseId,
                courseAction(courseId),
                metadata("courseId", courseId, "courseTitle", safeCourseTitle)
        );
    }

    NotificationMessage coursePublishedForLearners(String courseId, String courseTitle) {
        String safeCourseTitle = defaultText(courseTitle, "khóa học bạn đang theo dõi");
        return message(
                NotificationKind.COURSE_CONTENT_PUBLISHED,
                "Nội dung khóa học mới",
                "Khóa học \"" + safeCourseTitle + "\" vừa có nội dung mới. Vào học ngay nhé.",
                "Nội dung mới - " + safeCourseTitle,
                paragraphs(
                        "Khóa học \"" + safeCourseTitle + "\" vừa có nội dung mới.",
                        "Hãy quay lại CINX để tiếp tục lộ trình học của bạn."
                ),
                courseId,
                courseAction(courseId),
                metadata("courseId", courseId, "courseTitle", safeCourseTitle)
        );
    }

    NotificationMessage courseApprovalRequested(String courseId, String courseTitle, String instructorName) {
        String safeCourseTitle = defaultText(courseTitle, "một khóa học");
        String safeInstructorName = defaultText(instructorName, "Một giảng viên");
        return message(
                NotificationKind.COURSE_APPROVAL_REQUESTED,
                "Khóa học chờ duyệt",
                safeInstructorName + " đã gửi khóa học \"" + safeCourseTitle + "\" để chờ duyệt.",
                "Khóa học chờ duyệt - " + safeCourseTitle,
                paragraphs(safeInstructorName + " đã gửi khóa học \"" + safeCourseTitle + "\" để chờ duyệt."),
                courseId,
                "/admin/courses/" + courseId,
                metadata("courseId", courseId, "courseTitle", safeCourseTitle, "instructorName", safeInstructorName)
        );
    }

    /** roleLabel is the Vietnamese role ("Quản lý" / "Biên tập"); the invitee answers in their Khoá học › Lời mời. */
    NotificationMessage courseCollaboratorInvited(String courseId, String courseTitle, String inviterName, String roleLabel) {
        String safeCourseTitle = defaultText(courseTitle, "một khóa học");
        String safeInviterName = defaultText(inviterName, "Một giảng viên");
        String safeRole = defaultText(roleLabel, "cùng dạy");
        return message(
                NotificationKind.COURSE_COLLABORATOR_INVITED,
                "Lời mời cùng dạy",
                safeInviterName + " mời bạn làm " + safeRole + " khóa học \"" + safeCourseTitle + "\".",
                "Lời mời cùng dạy - " + safeCourseTitle,
                paragraphs(
                        safeInviterName + " mời bạn làm " + safeRole + " khóa học \"" + safeCourseTitle + "\".",
                        "Mở Kênh giảng viên › Khoá học › Lời mời để nhận lời hoặc từ chối."
                ),
                courseId,
                "/instructor/courses?tab=invitations",
                metadata("courseId", courseId, "courseTitle", safeCourseTitle, "inviterName", safeInviterName, "role", safeRole)
        );
    }
}
