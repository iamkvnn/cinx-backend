package com.cinx.notification.dispatch.application;

import static com.cinx.notification.dispatch.application.TemplateSupport.*;

/** Copy about an instructor application: the admins' notice of a new one, the email on approval or rejection, and a partnership ending. */
final class InstructorTemplates {
    private static final String SIGN_OFF = "Trân trọng,";
    private static final String TEAM = "Đội ngũ Cinx";

    /** The in-app and push notice to admins; it names no one, so it takes no data. */
    NotificationMessage instructorPending() {
        String title = "Có một giảng viên mới cần được xác minh!";
        String message = "Xin chào, có một giảng viên mới đã đăng ký và cần được xác minh. "
                + "Vui lòng kiểm tra và xác minh hồ sơ của giảng viên này để họ có thể bắt đầu tạo khóa học.";
        return message(NotificationKind.INSTRUCTOR_PENDING, title, message, title, paragraphs(message), null, null, null);
    }

    NotificationMessage instructorVerified(String userId, String name) {
        String subject = "Chúc mừng bạn đã trở thành giảng viên!";
        return message(
                NotificationKind.INSTRUCTOR_VERIFIED,
                subject,
                "Bạn đã được xác minh là giảng viên.",
                subject,
                paragraphs(
                        greeting(name),
                        "Chúng tôi rất vui mừng thông báo rằng bạn đã được xác minh là giảng viên trên nền tảng của chúng tôi. "
                                + "Bạn có thể bắt đầu tạo khóa học và chia sẻ kiến thức của mình với cộng đồng học viên.",
                        "Nếu bạn có bất kỳ câu hỏi nào, đừng ngần ngại liên hệ với chúng tôi.",
                        "Chúc bạn thành công trong hành trình giảng dạy!",
                        SIGN_OFF,
                        TEAM
                ),
                userId,
                null,
                metadata("userId", userId)
        );
    }

    NotificationMessage instructorRejected(String userId, String name) {
        String subject = "Thông báo về việc xác minh giảng viên";
        return message(
                NotificationKind.INSTRUCTOR_REJECTED,
                subject,
                "Yêu cầu xác minh giảng viên của bạn đã bị từ chối.",
                subject,
                paragraphs(
                        greeting(name),
                        "Chúng tôi rất tiếc phải thông báo rằng yêu cầu xác minh giảng viên của bạn đã bị từ chối. "
                                + "Điều này có thể do một số lý do, chẳng hạn như thông tin không đầy đủ hoặc không phù hợp với tiêu chí của chúng tôi.",
                        "Nếu bạn muốn biết thêm chi tiết hoặc cần hỗ trợ để cải thiện hồ sơ của mình, vui lòng liên hệ với chúng tôi.",
                        "Chúng tôi đánh giá cao sự quan tâm của bạn và hy vọng sẽ có cơ hội hợp tác trong tương lai.",
                        SIGN_OFF,
                        TEAM
                ),
                userId,
                null,
                metadata("userId", userId)
        );
    }

    NotificationMessage partnershipTerminated(String userId, String name, String reasonType, String reasonDetail) {
        String subject = "Thông báo về việc chấm dứt hợp tác giảng dạy";
        return message(
                NotificationKind.PARTNERSHIP_TERMINATED,
                subject,
                "CINX đã ngưng hợp tác giảng dạy với bạn.",
                subject,
                paragraphs(
                        greeting(name),
                        "Chúng tôi rất tiếc phải thông báo rằng CINX quyết định ngưng hợp tác giảng dạy với bạn kể từ thời điểm này. "
                                + "Tài khoản giảng viên của bạn đã bị khóa và bạn sẽ không thể đăng nhập vào nền tảng được nữa.",
                        reasonType == null ? null : "Ly do: " + reasonType,
                        reasonType == null || reasonDetail == null ? null : "Chi tiet: " + reasonDetail,
                        "Toàn bộ số dư hiện tại trong tài khoản giảng viên của bạn sẽ được CINX thanh toán đầy đủ "
                                + "trong vòng 7 ngày làm việc qua thông tin tài khoản đã đăng ký.",
                        "Nếu bạn có bất kỳ thắc mắc hoặc cần thêm thông tin, vui lòng phản hồi qua email này để được hỗ trợ.",
                        SIGN_OFF,
                        TEAM
                ),
                userId,
                null,
                metadata("userId", userId)
        );
    }

    private String greeting(String name) {
        return "Xin chào " + defaultText(name, "bạn") + ",";
    }
}
