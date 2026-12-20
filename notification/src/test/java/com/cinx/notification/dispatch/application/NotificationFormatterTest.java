package com.cinx.notification.dispatch.application;

import org.assertj.core.api.InstanceOfAssertFactories;
import org.junit.jupiter.api.Test;
import org.springframework.web.util.HtmlUtils;

import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class NotificationFormatterTest {

    private final NotificationFormatter formatter = new NotificationFormatter();

    @Test
    void coursePublishedForLearnersBuildsVietnamesePayloadWithAction() {
        NotificationMessage message = formatter.coursePublishedForLearners("course-1", "Java <Basic>");

        assertThat(message.type()).isEqualTo("COURSE_CONTENT_PUBLISHED");
        assertThat(message.title()).isEqualTo("Nội dung khóa học mới");
        assertThat(message.message()).contains("\"Java <Basic>\"");
        assertThat(message.actionUrl()).isEqualTo("/courses/course-1");
        assertThat(message.metadata()).containsEntry("courseId", "course-1");
        assertThat(message.htmlBody()).contains("Java &lt;Basic&gt;");
        assertThat(message.inAppPayload(List.of("user-1")))
                .containsEntry("type", "COURSE_CONTENT_PUBLISHED")
                .containsEntry("referenceId", "course-1")
                .containsEntry("actionUrl", "/courses/course-1");
    }

    @Test
    void dailyReminderBuildsPushData() {
        NotificationMessage message = formatter.dailyReminder("XP", 50, 10, "lesson-1");

        assertThat(message.title()).isEqualTo("Đừng để mất nhịp học");
        assertThat(message.message()).contains("50 XP");
        assertThat(message.pushPayload(List.of("user-1")).get("data"))
                .asInstanceOf(InstanceOfAssertFactories.MAP)
                .containsEntry("type", "DAILY_LEARNING_REMINDER")
                .containsEntry("targetItemId", "lesson-1");
    }

    @Test
    void campusEventScheduledNamesTheZoneTheEventAndItsLocalTime() {
        NotificationMessage message = formatter.campusEventScheduled("ev-1", "z-1", "Khu của cô Lan", "Quiz <React>",
                "quiz", Instant.parse("2026-11-13T13:00:00Z"));

        assertThat(message.type()).isEqualTo("CAMPUS_EVENT_SCHEDULED");
        assertThat(message.message())
                .isEqualTo("Khu của cô Lan vừa lên lịch quiz \"Quiz <React>\" lúc 20:00 thứ Sáu 13/11. Bật nhắc để không bỏ lỡ nhé.");
        assertThat(message.actionUrl()).isEqualTo("/campus?zone=z-1");
        assertThat(message.htmlBody()).contains("Quiz &lt;React&gt;");
        assertThat(message.metadata()).containsEntry("startsAt", "2026-11-13T13:00:00Z").containsEntry("kind", "quiz");
    }

    @Test
    void campusEventReminderAndCancellationKeepTheVietnamClockAcrossMidnight() {
        // 17:30 UTC is 00:30 the next day in Vietnam
        Instant startsAt = Instant.parse("2026-11-15T17:30:00Z");

        assertThat(formatter.campusEventReminder("ev-1", "z-1", "Khu của thầy Minh", "Hỏi đáp AI", "meetup", startsAt).message())
                .isEqualTo("Buổi giao lưu \"Hỏi đáp AI\" ở Khu của thầy Minh bắt đầu lúc 00:30 thứ Hai 16/11. Vào khu thôi!");
        NotificationMessage changed = formatter.campusEventChanged("ev-1", "z-1", "Khu của thầy Minh", "Hỏi đáp AI", "meetup", startsAt);
        assertThat(changed.type()).isEqualTo("CAMPUS_EVENT_CHANGED");
        assertThat(changed.message())
                .isEqualTo("Buổi giao lưu \"Hỏi đáp AI\" ở Khu của thầy Minh nay diễn ra lúc 00:30 thứ Hai 16/11. Nhắc hẹn của bạn vẫn còn.");
        NotificationMessage cancelled = formatter.campusEventCancelled("ev-1", "z-1", "Khu của thầy Minh", "Hỏi đáp AI", startsAt);
        assertThat(cancelled.type()).isEqualTo("CAMPUS_EVENT_CANCELLED");
        assertThat(cancelled.message()).isEqualTo("Sự kiện \"Hỏi đáp AI\" ở Khu của thầy Minh lúc 00:30 thứ Hai 16/11 đã bị hủy.");
    }

    @Test
    void instructorWorkNamesTheCourseAndOpensTheInbox() {
        NotificationMessage assignment = formatter.instructorWork("ASSIGNMENT_SUBMITTED", "c1", "SQL <cơ bản>", "Thiết kế lược đồ");
        assertThat(assignment.type()).isEqualTo("ASSIGNMENT_SUBMITTED");
        assertThat(assignment.message())
                .isEqualTo("Một học viên vừa nộp bài \"Thiết kế lược đồ\" trong khóa học \"SQL <cơ bản>\". Vào hộp việc để chấm.");
        assertThat(assignment.actionUrl()).isEqualTo("/instructor/inbox");
        assertThat(assignment.htmlBody()).contains("SQL &lt;cơ bản&gt;");

        assertThat(formatter.instructorWork("ASSIGNMENT_SUBMITTED", "c1", null, null).message())
                .isEqualTo("Một học viên vừa nộp bài trong khóa học \"khóa học của bạn\". Vào hộp việc để chấm.");
        assertThat(formatter.instructorWork("QUIZ_ESSAY_SUBMITTED", "c1", "SQL", null).type()).isEqualTo("QUIZ_ESSAY_SUBMITTED");
        assertThat(formatter.instructorWork("COURSE_REJECTED", "c1", "SQL", null).title()).isEqualTo("Khóa học chưa được duyệt");
        assertThat(formatter.instructorWork("SOMETHING_ELSE", "c1", "SQL", null)).isNull();
    }

    @Test
    void campusThreadReplyNamesTheReplierAndTheThreadAndLinksToIt() {
        NotificationMessage message = formatter.campusThreadReply("t 1", "r-1", "zone", "z-1", "Lớp Thảo", "Hỏi về <JOIN>", "Minh");

        assertThat(message.type()).isEqualTo("CAMPUS_THREAD_REPLY");
        assertThat(message.message()).isEqualTo("Minh vừa trả lời bài \"Hỏi về <JOIN>\" của bạn ở Lớp Thảo.");
        assertThat(message.actionUrl()).isEqualTo("/campus?zone=z-1&thread=t+1");
        assertThat(message.htmlBody()).contains("Hỏi về &lt;JOIN&gt;");
        assertThat(message.metadata()).containsEntry("threadId", "t 1").containsEntry("placeKind", "zone").containsEntry("replyId", "r-1");
        assertThat(formatter.campusThreadReply("t-1", "r-1", "club", "c-1", null, "Ôn SQL", "Lan").message())
                .isEqualTo("Lan vừa trả lời bài \"Ôn SQL\" của bạn trên bảng tin Campus.");
        assertThat(formatter.campusThreadReply("t-1", "r-1", "club", "c-1", " ", " ", null).message())
                .isEqualTo("Một bạn học vừa trả lời bài viết của bạn trên bảng tin Campus.");
    }

    @Test
    void lessonBuildReadyAsksTheAuthorToReviewAndOpensTheAiWorkspace() {
        NotificationMessage message = formatter.lessonBuildFinished("b-1", "c1", "l 1", "Vòng lặp", "VIDEO", "READY");

        assertThat(message.type()).isEqualTo("AI_LESSON_BUILD_READY");
        assertThat(message.title()).isEqualTo("Bài học AI đã sẵn sàng để duyệt");
        assertThat(message.message()).contains("Video", "«Vòng lặp»");
        assertThat(message.actionUrl()).isEqualTo("/instructor/courses/c1/edit?lesson=l+1&ai=open");
        assertThat(message.metadata()).containsEntry("buildId", "b-1").containsEntry("kind", "VIDEO").containsEntry("outcome", "READY");
    }

    @Test
    void lessonBuildFailureSaysSoAndNamesTheKind() {
        NotificationMessage message = formatter.lessonBuildFinished("b-1", "c1", "l1", null, "READING_PDF", "FAILED");

        assertThat(message.type()).isEqualTo("AI_LESSON_BUILD_FAILED");
        assertThat(message.title()).isEqualTo("Tạo bài học bằng AI không thành công");
        assertThat(message.message()).contains("Tài liệu PDF", "«bài học»");
        assertThat(message.actionUrl()).isEqualTo("/instructor/courses/c1/edit?lesson=l1&ai=open");
    }

    @Test
    void instructorMailsKeepTheOriginalSubjectsAndEscapeTheName() {
        NotificationMessage verified = formatter.instructorVerified("u-1", "Lan <b>");
        NotificationMessage rejected = formatter.instructorRejected("u-1", null);

        assertThat(verified.subject()).isEqualTo("Chúc mừng bạn đã trở thành giảng viên!");
        assertThat(verified.htmlBody()).contains("Lan &lt;b&gt;,").doesNotContain("<b>");
        assertThat(plain(verified)).contains("Xin chào Lan <b>,").contains("Đội ngũ Cinx");
        assertThat(rejected.subject()).isEqualTo("Thông báo về việc xác minh giảng viên");
        assertThat(plain(rejected)).contains("Xin chào bạn,");
    }

    @Test
    void partnershipTerminatedMailNamesTheReasonOnlyWhenOneWasGiven() {
        NotificationMessage withReason = formatter.partnershipTerminated("u-1", "Lan", "POLICY_VIOLATION", "Spam");
        NotificationMessage withoutReason = formatter.partnershipTerminated("u-1", "Lan", null, null);

        assertThat(withReason.subject()).isEqualTo("Thông báo về việc chấm dứt hợp tác giảng dạy");
        assertThat(plain(withReason)).contains("Ly do: POLICY_VIOLATION").contains("Chi tiet: Spam");
        assertThat(plain(withoutReason)).doesNotContain("Ly do").contains("7 ngày làm việc");
    }

    /** The body with entities decoded, so the copy can be read as written. */
    private String plain(NotificationMessage message) {
        return HtmlUtils.htmlUnescape(message.htmlBody());
    }
}
